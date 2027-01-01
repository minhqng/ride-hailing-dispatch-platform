extern alias DriverSvc;
extern alias MatchingSvc;

using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using RabbitMQ.Client;
using RideHailing.Messaging;
using D = DriverSvc::Driver.Infrastructure.Persistence;
using DA = DriverSvc::Driver.Application;
using DM = DriverSvc::Driver.Messaging;
using M = MatchingSvc::Matching.Infrastructure.Persistence;
using MA = MatchingSvc::Matching.Application;
using MM = MatchingSvc::Matching.Messaging;
using Options = DriverSvc::DriverMatchingRelay.IsolatedRelayOptions;
using Publisher = DriverSvc::DriverMatchingRelay.IsolatedRelayPublisher;
using IPublisher = DriverSvc::DriverMatchingRelay.IIsolatedRelayPublisher;

namespace DriverMatching.Integration;

// Every live transport below targets only the fixture's disposable vhost/direct sink.
// The sink is not Trip and receiving its body proves no downstream business effect.
public sealed class BoundedRelayBrokerTests(RelayBrokerFixture fixture) : IClassFixture<RelayBrokerFixture>
{
    private sealed class Clock : TimeProvider
    {
        private DateTimeOffset now = DateTimeOffset.UtcNow;
        public override DateTimeOffset GetUtcNow() => now;
        public void Advance() => now += TimeSpan.FromSeconds(20);
    }

    private static D.DriverOutboxStore Store(DbContextOptions<D.DriverDbContext> db, Clock clock, int attempts = 3) =>
        new(db, clock, new(attempts, TimeSpan.FromSeconds(15), TimeSpan.FromSeconds(1)));

    private DM.DriverOutboxRelay Relay(D.DriverOutboxStore store, IPublisher publisher, Options? options = null) =>
        new(store, publisher, options ?? fixture.Settings, Options.EnvironmentName);

    private static async Task<D.DriverOutboxRecord> ReserveAsync(DbContextOptions<D.DriverDbContext> options,
        Clock clock, string? correlation = "original-correlation", int? round = 4)
    {
        var id = "relay-" + Guid.NewGuid().ToString("N");
        await using var db = new D.DriverDbContext(options);
        db.Drivers.Add(D.DriverRecord.Available(id, 7, clock.GetUtcNow().UtcDateTime));
        await db.SaveChangesAsync();
        var outcome = await new DA.ReserveDriverService(options, clock, new DA.DeferredDriverReservationProjection())
            .ReserveAsync(new(id, Guid.NewGuid(), Guid.NewGuid(), 7, new(round, correlation, null)));
        Assert.IsType<DA.ReserveDriverOutcome.Reserved>(outcome);
        var intent = await db.Outbox.AsNoTracking().SingleAsync(r => r.DriverId == id);
        var authority = await db.Drivers.AsNoTracking().SingleAsync(r => r.DriverId == id);
        Assert.Equal(D.DriverRowStatuses.Reserved, authority.Status);
        Assert.Equal(intent.AggregateVersion, authority.Version);
        Assert.Equal(intent.ReservationId, authority.ReservationId);
        return intent;
    }

    private static async Task<D.DriverOutboxRecord> RowAsync(DbContextOptions<D.DriverDbContext> options, Guid id)
    {
        await using var db = new D.DriverDbContext(options);
        return await db.Outbox.AsNoTracking().SingleAsync(r => r.MessageId == id);
    }

    private static async Task AssertBodyAsync(IChannel sink, string queue, Guid id, string original)
    {
        var received = await sink.BasicGetAsync(queue, autoAck: false);
        Assert.NotNull(received);
        Assert.Equal(id.ToString("D"), received.BasicProperties.MessageId);
        using var stored = JsonDocument.Parse(original);
        using var wire = JsonDocument.Parse(received.Body);
        Assert.True(JsonElement.DeepEquals(stored.RootElement, wire.RootElement));
        Assert.Equal(stored.RootElement.GetProperty("messageType").GetString(), received.BasicProperties.Type);
        Assert.Equal(stored.RootElement.GetProperty("correlationId").GetString(), received.BasicProperties.CorrelationId);
        // ACK is a separate sink action after comparing received content; SENT is already durable.
        await sink.BasicAckAsync(received.DeliveryTag, multiple: false);
    }

    [Theory]
    [InlineData(null)]
    [InlineData("cancelled")]
    public async Task DriverAuthorityAndReleaseReachRealBrokerWithOriginalIdentityAndFencedSent(string? releaseReason)
    {
        var options = await fixture.DriverAsync(); var clock = new Clock();
        var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        var relay = Relay(Store(options, clock), publisher);
        Assert.True(await relay.RunOnceAsync());
        var sent = await RowAsync(options, original.MessageId);
        Assert.Equal("SENT", sent.DeliveryState); Assert.Equal(1, sent.AttemptCount); Assert.NotNull(sent.ConfirmedAt);
        Assert.Equal(original.EnvelopeJson, sent.EnvelopeJson);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
        Assert.IsType<DA.ReleaseDriverOutcome.Released>(await new DA.ReleaseDriverService(options, clock, new DA.DeferredDriverReservationProjection())
            .ReleaseAsync(new(original.DriverId, original.TripId!.Value, original.ReservationId!.Value, releaseReason, new(CausationId: "release-command"))));
        // Cursor wraps at end; a newly inserted UUID can sort before the previous claim.
        for (var i = 0; i < 3; i++) await relay.RunOnceAsync();
        await using var db = new D.DriverDbContext(options);
        var release = await db.Outbox.SingleAsync(r => r.MessageType == "DriverReservationReleased");
        Assert.Equal("SENT", release.DeliveryState);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, release.MessageId, release.EnvelopeJson);
    }

    [Theory]
    [InlineData("DriverAvailable")]
    [InlineData("DriverOffline")]
    public async Task ContractValidTransportFixturePreservesNonReservationEvent(string type)
    {
        // Existing online/offline API writers lack correlation. This fixture proves transport
        // only, using the existing transaction-enforcing writer with explicit source lineage.
        var options = await fixture.DriverAsync(); var clock = new Clock();
        await using (var db = new D.DriverDbContext(options))
        {
            await using var tx = await db.Database.BeginTransactionAsync();
            var status = type == "DriverAvailable" ? D.DriverRowStatuses.Available : D.DriverRowStatuses.Offline;
            db.Drivers.Add(D.DriverRecord.Create("transport-fixture", status, 1, null, null, clock.GetUtcNow().UtcDateTime));
            await D.DriverOutboxWriter.WriteAsync(db, "transport-fixture", 1, type, clock.GetUtcNow().UtcDateTime, new(CorrelationId: "fixture-correlation"));
            await tx.CommitAsync();
        }
        await using var read = new D.DriverDbContext(options); var original = await read.Outbox.SingleAsync();
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        Assert.True(await Relay(Store(options, clock), publisher).RunOnceAsync());
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
        Assert.Equal("SENT", (await RowAsync(options, original.MessageId)).DeliveryState);
    }

    [Fact]
    public async Task MatchingActualNoDriverPublishesOriginalPascalCaseTerminalIntent()
    {
        var options = await fixture.MatchingAsync(); var clock = new Clock();
        var original = await fixture.TerminalIntentAsync(options, clock);
        var trip = original.TripId;
        await using var db = new M.MatchingDbContext(options);
        var settings = JsonSerializer.Deserialize<MatchingSvc::DriverMatchingRelay.IsolatedRelayOptions>(JsonSerializer.Serialize(fixture.Settings))! with { ApprovedEvents = ["MatchingFailed"] };
        var store = new M.MatchingOutboxStore(options, clock, new(3, TimeSpan.FromSeconds(15), TimeSpan.FromSeconds(1)));
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new MatchingSvc::DriverMatchingRelay.IsolatedRelayPublisher(settings);
        Assert.True(await new MM.MatchingOutboxRelay(store, publisher, settings, Options.EnvironmentName).RunOnceAsync());
        await AssertBodyAsync(channel, settings.Exchange, original.MessageId, original.EnvelopeJson);
        using var json = JsonDocument.Parse(original.EnvelopeJson);
        var payload = json.RootElement.GetProperty("payload");
        Assert.Equal(trip, payload.GetProperty("TripId").GetGuid());
        Assert.Equal(4, payload.GetProperty("MatchingRound").GetInt32());
        Assert.Equal(original.MessageId, payload.GetProperty("ResultIdentity").GetGuid());
        Assert.Equal(json.RootElement.GetProperty("aggregateVersion").GetInt64(), payload.GetProperty("WorkflowVersion").GetInt64());
        Assert.False(payload.TryGetProperty("tripId", out _));
        var sent = await db.MatchingOutbox.AsNoTracking().SingleAsync();
        Assert.Equal("SENT", sent.DeliveryState); Assert.Equal(original.EnvelopeJson, sent.EnvelopeJson);
    }

    [Theory]
    [InlineData(null, 4)]
    [InlineData("original-correlation", null)]
    public async Task AuthenticAbsentLineageStaysPendingWithoutAttempts(string? correlation, int? round)
    {
        var options = await fixture.DriverAsync(); var clock = new Clock();
        var original = await ReserveAsync(options, clock, correlation, round);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        var relay = Relay(Store(options, clock), publisher);
        for (var i = 0; i < 5; i++) Assert.False(await relay.RunOnceAsync());
        var pending = await RowAsync(options, original.MessageId);
        Assert.Equal("PENDING", pending.DeliveryState); Assert.Equal(0, pending.AttemptCount);
        Assert.Equal(original.EnvelopeJson, pending.EnvelopeJson); Assert.Null(pending.ConfirmedAt);
        Assert.Null(await channel.BasicGetAsync(fixture.Settings.Exchange, true));
    }

    [Fact]
    public async Task BoundedCursorPassesExcludedPagesWithoutStarvingEligibleWork()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock();
        // Multiple authentic legacy intents, then one eligible event. Sort by PostgreSQL UUID order.
        for (var i = 0; i < 5; i++)
        {
            var id = "legacy-" + i;
            await using var db = new D.DriverDbContext(options);
            db.Drivers.Add(D.DriverRecord.Available(id, 0, clock.GetUtcNow().UtcDateTime)); await db.SaveChangesAsync();
            await new DA.ReserveDriverService(options, clock, new DA.DeferredDriverReservationProjection()).ReserveAsync(new(id, Guid.NewGuid(), Guid.NewGuid(), 0));
        }
        var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        var relay = Relay(Store(options, clock), publisher, fixture.Settings with { ScanLimit = 1 });
        for (var i = 0; i < 14; i++) await relay.RunOnceAsync();
        Assert.Equal("SENT", (await RowAsync(options, original.MessageId)).DeliveryState);
        await using var read = new D.DriverDbContext(options);
        Assert.All(await read.Outbox.Where(r => r.MessageId != original.MessageId).ToListAsync(), r => { Assert.Equal(0, r.AttemptCount); Assert.Equal("PENDING", r.DeliveryState); });
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
    }

    [Fact]
    public async Task UnsupportedDestinationDoesNotClaimValidIntent()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        await using var publisher = new Publisher(fixture.Settings);
        var relay = Relay(Store(options, clock), publisher, fixture.Settings with { ApprovedEvents = ["DriverOffline"] });
        for (var i = 0; i < 3; i++) Assert.False(await relay.RunOnceAsync());
        Assert.Equal(0, (await RowAsync(options, original.MessageId)).AttemptCount);
        Assert.Equal("idle", publisher.Status);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task CorrelationBeyondAmqpUtf8LimitIsExcludedWithoutAttempt(bool unicode)
    {
        var options = await fixture.DriverAsync(); var clock = new Clock();
        var correlation = new string(unicode ? 'é' : 'a', unicode ? 128 : 256);
        var original = await ReserveAsync(options, clock, correlation);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        var message = JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(original.EnvelopeJson)!;
        // Verify the pinned, actual shared primitive rejects the transport metadata, before using the relay.
        await using (var shared = await ConfirmedPublisher.CreateAsync(connection))
            await Assert.ThrowsAnyAsync<ArgumentException>(() => shared.PublishAsync(fixture.Settings.Exchange, fixture.Settings.RoutingKey, message));
        await using var publisher = new Publisher(fixture.Settings);
        var relay = Relay(Store(options, clock), publisher);
        for (var i = 0; i < 3; i++) Assert.False(await relay.RunOnceAsync());
        var pending = await RowAsync(options, original.MessageId);
        Assert.Equal("PENDING", pending.DeliveryState); Assert.Equal(0, pending.AttemptCount);
        Assert.Equal(original.EnvelopeJson, pending.EnvelopeJson);
        Assert.Null(await channel.BasicGetAsync(fixture.Settings.Exchange, true));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task CorrelationAtAmqpUtf8BoundaryPublishesUnchanged(bool unicode)
    {
        var options = await fixture.DriverAsync(); var clock = new Clock();
        var correlation = unicode ? new string('é', 127) + "a" : new string('a', 255);
        var original = await ReserveAsync(options, clock, correlation);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        Assert.True(await Relay(Store(options, clock), publisher).RunOnceAsync());
        Assert.Equal("SENT", (await RowAsync(options, original.MessageId)).DeliveryState);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
    }

    [Fact]
    public async Task MandatoryUnroutableNeverSentAndRecoveryIsThrottled()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(bound: false); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        var relay = Relay(Store(options, clock), publisher);
        Assert.True(await relay.RunOnceAsync()); Assert.Equal("Unroutable", relay.Status);
        var row = await RowAsync(options, original.MessageId);
        Assert.Equal("RETRY_WAIT", row.DeliveryState); Assert.Null(row.ConfirmedAt);
        for (var i = 0; i < 3; i++) Assert.False(await relay.RunOnceAsync());
        Assert.Equal(1, (await RowAsync(options, original.MessageId)).AttemptCount);
    }

    [Fact]
    public async Task BrokerEndpointOutageLeavesDurableLeaseWithoutFalseSent()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        // A test-owned bound TCP listener that is not accepting AMQP forces the finite handshake deadline.
        using var listener = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Loopback, 0);
        listener.Start();
        var settings = fixture.Settings with { Host = "127.0.0.1", Port = ((System.Net.IPEndPoint)listener.LocalEndpoint).Port };
        await using var publisher = new Publisher(settings);
        var relay = Relay(Store(options, clock), publisher, settings);
        Assert.True(await relay.RunOnceAsync());
        Assert.Equal("Unknown", relay.Status);
        var row = await RowAsync(options, original.MessageId);
        Assert.Equal("LEASED", row.DeliveryState); Assert.Null(row.ConfirmedAt);
        Assert.Equal(original.EnvelopeJson, row.EnvelopeJson);
    }

    [Fact]
    public async Task RealChannelNotFoundFailureRecreatesPublisherAndReplaysOriginalIdentity()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await channel.ExchangeDeleteAsync(fixture.Settings.Exchange);
        await using var publisher = new Publisher(fixture.Settings);
        var relay = Relay(Store(options, clock), publisher);
        Assert.True(await relay.RunOnceAsync()); Assert.Equal("Unknown", relay.Status);
        Assert.Equal("LEASED", (await RowAsync(options, original.MessageId)).DeliveryState);
        await Task.Delay(TimeSpan.FromSeconds(1.1)); // configured reconnect backoff, not a race barrier
        Assert.False(await relay.RunOnceAsync());
        Assert.Equal("Unknown", relay.Status); // an empty poll must not turn known degradation healthy
        await channel.ExchangeDeclareAsync(fixture.Settings.Exchange, ExchangeType.Direct);
        await channel.QueueBindAsync(fixture.Settings.Exchange, fixture.Settings.Exchange, fixture.Settings.RoutingKey);
        clock.Advance();
        var recovered = Relay(Store(options, clock), publisher);
        Assert.True(await recovered.RunOnceAsync()); Assert.Equal("Confirmed", recovered.Status);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
        Assert.Equal(2, (await RowAsync(options, original.MessageId)).AttemptCount);
    }

    private sealed class BarrierPublisher(IPublisher inner, Func<PublishOutcome, CancellationToken, Task<PublishOutcome>> after) : IPublisher
    {
        public async Task<PublishOutcome> PublishAsync(MessageEnvelopeV1<JsonElement> message, CancellationToken ct) => await after(await inner.PublishAsync(message, ct), ct);
        public ValueTask DisposeAsync() => ValueTask.CompletedTask; // caller owns inner
    }

    private sealed class NackPublisher : IPublisher
    {
        public Task<PublishOutcome> PublishAsync(MessageEnvelopeV1<JsonElement> message, CancellationToken ct) => Task.FromResult(PublishOutcome.Nacked);
        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }

    [Fact]
    public async Task FaultControlledNackUsesExistingBoundedRetryAndNeverSent()
    {
        // A transport seam exercises a NACK response; this is not a real broker NACK claim.
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        await using var publisher = new NackPublisher();
        for (var attempt = 0; attempt < 2; attempt++)
        {
            Assert.True(await Relay(Store(options, clock, 2), publisher).RunOnceAsync());
            var row = await RowAsync(options, original.MessageId);
            Assert.Null(row.ConfirmedAt); Assert.Equal("Nacked", row.LastOutcome);
            Assert.Equal(attempt == 0 ? "RETRY_WAIT" : "PARKED", row.DeliveryState);
            clock.Advance();
        }
        Assert.Equal(2, (await RowAsync(options, original.MessageId)).AttemptCount);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task LostConfirmationOrCrashAfterActualConfirmReplaysSameMessage(bool crash)
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        var fault = new BarrierPublisher(publisher, (outcome, _) =>
        {
            Assert.Equal(PublishOutcome.Confirmed, outcome);
            if (crash) throw new InvalidOperationException("test-only-crash-before-settlement");
            return Task.FromResult(PublishOutcome.Unknown);
        });
        var relay = Relay(Store(options, clock), fault);
        if (crash) await Assert.ThrowsAsync<InvalidOperationException>(() => relay.RunOnceAsync());
        else Assert.True(await relay.RunOnceAsync());
        Assert.Equal("LEASED", (await RowAsync(options, original.MessageId)).DeliveryState);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
        clock.Advance();
        Assert.True(await Relay(Store(options, clock), publisher).RunOnceAsync());
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
        Assert.Equal("SENT", (await RowAsync(options, original.MessageId)).DeliveryState);
    }

    [Fact]
    public async Task IndependentRelayCannotClaimWhileFirstPublishesAndStaleConfirmCannotSettle()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var firstPublisher = new Publisher(fixture.Settings);
        await using var secondPublisher = new Publisher(fixture.Settings);
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var barrier = new BarrierPublisher(firstPublisher, async (outcome, ct) => { entered.SetResult(); await release.Task.WaitAsync(ct); return outcome; });
        var a = Relay(Store(options, clock), barrier); var b = Relay(Store(options, clock), secondPublisher);
        var active = a.RunOnceAsync(); await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        try
        {
            Assert.False(await b.RunOnceAsync());
            Assert.Equal(1, (await RowAsync(options, original.MessageId)).AttemptCount);
            // PostgreSQL NOWAIT proves the publication barrier is outside the lease transaction.
            await using var db = new D.DriverDbContext(options); await using var tx = await db.Database.BeginTransactionAsync();
            Assert.Single(await db.Outbox.FromSqlInterpolated($"SELECT * FROM driver_outbox WHERE \"MessageId\" = {original.MessageId} FOR UPDATE NOWAIT").ToListAsync());
            await tx.RollbackAsync();
            clock.Advance();
            Assert.True(await b.RunOnceAsync());
        }
        finally { release.TrySetResult(); }
        Assert.True(await active); Assert.Equal("lease-lost", a.Status);
        var row = await RowAsync(options, original.MessageId);
        Assert.Equal("SENT", row.DeliveryState); Assert.Equal(2, row.AttemptCount);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
    }

    [Fact]
    public async Task RetryBudgetParksExpiredUnknownWithoutMintingNewIntent()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        var unknown = new BarrierPublisher(publisher, (outcome, _) => { Assert.Equal(PublishOutcome.Confirmed, outcome); return Task.FromResult(PublishOutcome.Unknown); });
        for (var i = 0; i < 2; i++) { Assert.True(await Relay(Store(options, clock, 2), unknown).RunOnceAsync()); clock.Advance(); }
        Assert.False(await Relay(Store(options, clock, 2), publisher).RunOnceAsync());
        var parked = await RowAsync(options, original.MessageId);
        Assert.Equal("PARKED", parked.DeliveryState); Assert.Equal(2, parked.AttemptCount); Assert.Null(parked.ConfirmedAt);
        Assert.Equal(original.EnvelopeJson, parked.EnvelopeJson);
    }

    [Fact]
    public async Task CancellationAfterActualConfirmLeavesLeaseForBoundedRecovery()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(fixture.Settings);
        using var shutdown = new CancellationTokenSource();
        var cancelled = new BarrierPublisher(publisher, (outcome, _) => { shutdown.Cancel(); return Task.FromResult(outcome); });
        Assert.True(await Relay(Store(options, clock), cancelled).RunOnceAsync(shutdown.Token).WaitAsync(TimeSpan.FromSeconds(5)));
        Assert.Equal("LEASED", (await RowAsync(options, original.MessageId)).DeliveryState);
        clock.Advance(); Assert.True(await Relay(Store(options, clock), publisher).RunOnceAsync());
        Assert.Equal("SENT", (await RowAsync(options, original.MessageId)).DeliveryState);
    }

    [Fact]
    public void ProductionEnvironmentAndSharedRoutesAreRejectedBeforeClaim()
    {
        var valid = fixture.Settings;
        Assert.Throws<InvalidOperationException>(() => valid.Validate("Production", DM.DriverRelayEligibility.OwnedEvents));
        foreach (var invalid in new[] { valid with { Exchange = "ride.events.v1" }, valid with { RoutingKey = "driver.#" },
            valid with { VirtualHost = "/" }, valid with { Host = "rabbitmq" }, valid with { Password = "" },
            valid with { LeaseSeconds = 6 }, valid with { ApprovedEvents = ["MatchingFailed"] } })
            Assert.Throws<InvalidOperationException>(() => invalid.Validate(Options.EnvironmentName, DM.DriverRelayEligibility.OwnedEvents));
    }

    [Fact]
    public async Task DisabledBothHostsRegisterNoRelayEvenWithExistingBrokerSettings()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        await using var db = new D.DriverDbContext(options);
        using var driver = new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(b => b.UseEnvironment("Development")
            .UseSetting("RabbitMQ:HostName", fixture.Settings.Host)
            .UseSetting("ConnectionStrings:DriverDatabase", db.Database.GetConnectionString()));
        using var matching = new WebApplicationFactory<MatchingSvc::Program>().WithWebHostBuilder(b => b.UseEnvironment("Development"));
        Assert.True((await driver.CreateClient().GetAsync("/health/live")).IsSuccessStatusCode);
        Assert.True((await matching.CreateClient().GetAsync("/health/live")).IsSuccessStatusCode);
        Assert.DoesNotContain(driver.Services.GetServices<IHostedService>(), s => s is DM.DriverOutboxWorker);
        Assert.DoesNotContain(matching.Services.GetServices<IHostedService>(), s => s is MM.MatchingOutboxWorker);
        Assert.Null(driver.Services.GetService<IPublisher>());
        Assert.Null(matching.Services.GetService<MatchingSvc::DriverMatchingRelay.IIsolatedRelayPublisher>());
        Assert.Equal(0, (await RowAsync(options, original.MessageId)).AttemptCount);
    }

    [Fact]
    public async Task EnabledIsolatedDriverHostPublishesAndStopsItsWorkerWithinDeadline()
    {
        var options = await fixture.DriverAsync(); var clock = new Clock(); var original = await ReserveAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var db = new D.DriverDbContext(options);
        using var configured = new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(b =>
            fixture.ConfigureHost(b, "DriverDatabase", db.Database.GetConnectionString()!, fixture.Settings.ApprovedEvents));
        var client = configured.CreateClient();
        var worker = Assert.Single(configured.Services.GetServices<IHostedService>().OfType<DM.DriverOutboxWorker>());
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        while ((await RowAsync(options, original.MessageId)).DeliveryState != "SENT") await Task.Delay(50, deadline.Token);
        Assert.True((await client.GetAsync("/health/ready", deadline.Token)).IsSuccessStatusCode);
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(3));
        await worker.StopAsync(stop.Token).WaitAsync(stop.Token);
        await AssertBodyAsync(channel, fixture.Settings.Exchange, original.MessageId, original.EnvelopeJson);
    }
}
