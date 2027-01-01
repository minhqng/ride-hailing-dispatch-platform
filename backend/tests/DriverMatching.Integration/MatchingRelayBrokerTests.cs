extern alias MatchingSvc;

using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using RideHailing.Messaging;
using M = MatchingSvc::Matching.Infrastructure.Persistence;
using MM = MatchingSvc::Matching.Messaging;
using Options = MatchingSvc::DriverMatchingRelay.IsolatedRelayOptions;
using Publisher = MatchingSvc::DriverMatchingRelay.IsolatedRelayPublisher;
using IPublisher = MatchingSvc::DriverMatchingRelay.IIsolatedRelayPublisher;

namespace DriverMatching.Integration;

// A distinct class owns a distinct fixture/vhost, so xUnit cannot share a sink with Driver tests.
public sealed class MatchingRelayBrokerTests(RelayBrokerFixture fixture) : IClassFixture<RelayBrokerFixture>
{
    private sealed class Clock : TimeProvider
    {
        private DateTimeOffset now = DateTimeOffset.UtcNow;
        public override DateTimeOffset GetUtcNow() => now;
        public void Advance() => now += TimeSpan.FromSeconds(20);
    }

    private Options Settings => JsonSerializer.Deserialize<Options>(JsonSerializer.Serialize(fixture.Settings))! with { ApprovedEvents = ["MatchingFailed"] };
    private static M.MatchingOutboxStore Store(DbContextOptions<M.MatchingDbContext> options, Clock clock, int attempts = 3) =>
        new(options, clock, new(attempts, TimeSpan.FromSeconds(15), TimeSpan.FromSeconds(1)));
    private MM.MatchingOutboxRelay Relay(M.MatchingOutboxStore store, IPublisher publisher, Clock clock) => new(store, publisher, Settings, Options.EnvironmentName, clock);

    private sealed class Barrier(IPublisher inner, Func<PublishOutcome, CancellationToken, Task<PublishOutcome>> after) : IPublisher
    {
        public async Task<PublishOutcome> PublishAsync(MessageEnvelopeV1<JsonElement> message, CancellationToken ct) => await after(await inner.PublishAsync(message, ct), ct);
        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task MatchingUnknownOrCrashAfterRealConfirmationReplaysImmutableTerminalIdentity(bool crash)
    {
        var options = await fixture.MatchingAsync(); var clock = new Clock();
        var original = await fixture.TerminalIntentAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(Settings);
        var barrier = new Barrier(publisher, (outcome, _) =>
        {
            Assert.Equal(PublishOutcome.Confirmed, outcome);
            if (crash) throw new InvalidOperationException("test-only-confirm-before-settle");
            return Task.FromResult(PublishOutcome.Unknown);
        });
        var first = Relay(Store(options, clock), barrier, clock);
        if (crash) await Assert.ThrowsAsync<InvalidOperationException>(() => first.RunOnceAsync());
        else Assert.True(await first.RunOnceAsync());
        await using var db = new M.MatchingDbContext(options);
        Assert.Equal("LEASED", (await db.MatchingOutbox.AsNoTracking().SingleAsync()).DeliveryState);
        clock.Advance();
        Assert.True(await Relay(Store(options, clock), publisher, clock).RunOnceAsync());
        for (var i = 0; i < 2; i++)
        {
            var body = await channel.BasicGetAsync(Settings.Exchange, true);
            Assert.NotNull(body); Assert.Equal(original.MessageId.ToString("D"), body.BasicProperties.MessageId);
            using var json = JsonDocument.Parse(body.Body); using var stored = JsonDocument.Parse(original.EnvelopeJson);
            Assert.True(JsonElement.DeepEquals(stored.RootElement, json.RootElement));
        }
        var final = await db.MatchingOutbox.AsNoTracking().SingleAsync();
        Assert.Equal("SENT", final.DeliveryState); Assert.Equal(2, final.AttemptCount);
        Assert.Equal(original.EnvelopeJson, final.EnvelopeJson);
    }

    [Fact]
    public async Task MatchingLockedEligibilityExcludesInvalidMetadataWithoutSpendingAttempts()
    {
        var options = await fixture.MatchingAsync(); var clock = new Clock();
        var original = await fixture.TerminalIntentAsync(options, clock);
        var invalidId = Guid.NewGuid();
        var invalidTrip = Guid.NewGuid();
        await using var db = new M.MatchingDbContext(options);
        db.MatchingRounds.Add(M.MatchingRoundRecord.Create(invalidTrip, 4, "invalid-envelope-fixture",
            clock.GetUtcNow().UtcDateTime, 1000, 1, 60, null, "{}", clock.GetUtcNow().UtcDateTime));
        // JSONB admits a syntactically valid scalar; it is not a valid message envelope.
        db.MatchingOutbox.Add(new M.MatchingOutboxRecord { MessageId = invalidId, TripId = invalidTrip, MatchingRound = 4,
            CreatedAt = clock.GetUtcNow().UtcDateTime, EnvelopeJson = "\"invalid-envelope\"" });
        await db.SaveChangesAsync();
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(Settings);
        var relay = Relay(Store(options, clock), publisher, clock);
        for (var i = 0; i < 6; i++) await relay.RunOnceAsync();
        var invalid = await db.MatchingOutbox.AsNoTracking().SingleAsync(r => r.MessageId == invalidId);
        Assert.Equal("PENDING", invalid.DeliveryState); Assert.Equal(0, invalid.AttemptCount);
        Assert.Equal("SENT", (await db.MatchingOutbox.AsNoTracking().SingleAsync(r => r.MessageId == original.MessageId)).DeliveryState);
        var received = await channel.BasicGetAsync(Settings.Exchange, true);
        Assert.NotNull(received); Assert.Equal(original.MessageId.ToString("D"), received.BasicProperties.MessageId);
        Assert.Null(await channel.BasicGetAsync(Settings.Exchange, true));
    }

    [Fact]
    public async Task MatchingUtf8CorrelationTooLargeForAmqpRemainsPendingWithoutAttempts()
    {
        var options = await fixture.MatchingAsync(); var clock = new Clock();
        var original = await fixture.TerminalIntentAsync(options, clock, new string('é', 128));
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(Settings);
        var relay = Relay(Store(options, clock), publisher, clock);
        for (var i = 0; i < 3; i++) Assert.False(await relay.RunOnceAsync());
        await using var db = new M.MatchingDbContext(options);
        var pending = await db.MatchingOutbox.SingleAsync();
        Assert.Equal("PENDING", pending.DeliveryState); Assert.Equal(0, pending.AttemptCount);
        Assert.Equal(original.EnvelopeJson, pending.EnvelopeJson); Assert.Equal("idle", publisher.Status);
        Assert.Null(await channel.BasicGetAsync(Settings.Exchange, true));
    }

    [Fact]
    public async Task MatchingIndependentRelayCompetesThenFencesStaleConfirmation()
    {
        var options = await fixture.MatchingAsync(); var clock = new Clock();
        await fixture.TerminalIntentAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(Settings); await using var nextPublisher = new Publisher(Settings);
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var barrier = new Barrier(publisher, async (outcome, ct) => { entered.SetResult(); await release.Task.WaitAsync(ct); return outcome; });
        var first = Relay(Store(options, clock), barrier, clock); var second = Relay(Store(options, clock), nextPublisher, clock);
        var active = first.RunOnceAsync(); await entered.Task.WaitAsync(TimeSpan.FromSeconds(5));
        try
        {
            Assert.False(await second.RunOnceAsync());
            clock.Advance(); Assert.True(await second.RunOnceAsync());
        }
        finally { release.TrySetResult(); }
        Assert.True(await active); Assert.Equal("lease-lost", first.Status);
        await using var db = new M.MatchingDbContext(options);
        var final = await db.MatchingOutbox.SingleAsync();
        Assert.Equal("SENT", final.DeliveryState); Assert.Equal(2, final.AttemptCount);
    }

    [Fact]
    public async Task MatchingRealUnroutableFinalAttemptParksWithoutConfirmation()
    {
        var options = await fixture.MatchingAsync(); var clock = new Clock();
        await fixture.TerminalIntentAsync(options, clock);
        var sink = await fixture.SinkAsync(false); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var publisher = new Publisher(Settings);
        var relay = Relay(Store(options, clock, 1), publisher, clock);
        Assert.True(await relay.RunOnceAsync()); Assert.Equal("Unroutable", relay.Status);
        await using var db = new M.MatchingDbContext(options);
        var final = await db.MatchingOutbox.SingleAsync();
        Assert.Equal("PARKED", final.DeliveryState); Assert.Null(final.ConfirmedAt); Assert.Equal(1, final.AttemptCount);
    }

    [Fact]
    public async Task MatchingIsolatedHostResolvesItsOwnedWorkerPublishesAndStops()
    {
        var options = await fixture.MatchingAsync(); var clock = new Clock();
        var original = await fixture.TerminalIntentAsync(options, clock);
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var db = new M.MatchingDbContext(options);
        using var host = new WebApplicationFactory<MatchingSvc::Program>().WithWebHostBuilder(b =>
            fixture.ConfigureHost(b, "MatchingDatabase", db.Database.GetConnectionString()!, ["MatchingFailed"]));
        var client = host.CreateClient();
        var worker = Assert.Single(host.Services.GetServices<IHostedService>().OfType<MM.MatchingOutboxWorker>());
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(10));
        while ((await db.MatchingOutbox.AsNoTracking().SingleAsync()).DeliveryState != "SENT") await Task.Delay(50, deadline.Token);
        Assert.True((await client.GetAsync("/health/ready", deadline.Token)).IsSuccessStatusCode);
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(3));
        await worker.StopAsync(stop.Token).WaitAsync(stop.Token);
        var body = await channel.BasicGetAsync(Settings.Exchange, true);
        Assert.NotNull(body); Assert.Equal(original.MessageId.ToString("D"), body.BasicProperties.MessageId);
    }
}
