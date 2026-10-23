extern alias DriverSvc;
extern alias MatchingSvc;

using System.Diagnostics;
using System.Text.Json;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using RabbitMQ.Client;
using RideHailing.Messaging;
using D = DriverSvc::Driver.Infrastructure.Persistence;
using DM = DriverSvc::Driver.Messaging;
using M = MatchingSvc::Matching.Infrastructure.Persistence;
using MM = MatchingSvc::Matching.Messaging;
using O = DriverSvc::MemberB.Outbox.IsolatedRelayOptions;
using P = DriverSvc::MemberB.Outbox.IsolatedRelayPublisher;

namespace DriverMatching.Integration;

public sealed class RelayLifecycleTests(RelayBrokerFixture fixture) : IClassFixture<RelayBrokerFixture>
{
    private sealed class Clock : TimeProvider
    {
        public DateTimeOffset Now = DateTimeOffset.UtcNow;
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private async Task<(DbContextOptions<D.DriverDbContext> Options, D.DriverOutboxRecord Row, Clock Clock)> SeedAsync()
    {
        var clock = new Clock(); var options = await fixture.DriverAsync(); var id = Guid.NewGuid();
        var envelope = new MessageEnvelopeV1<DM.DriverTransitionPayload>(id, "DriverAvailable", 1, clock.Now,
            "lifecycle-original", null, "lifecycle-driver", 1, new("lifecycle-driver", null, null, null));
        await using var db = new D.DriverDbContext(options);
        db.Outbox.Add(new() { MessageId = id, DriverId = "lifecycle-driver", AggregateVersion = 1,
            MessageType = "DriverAvailable", OccurredAt = clock.Now.UtcDateTime,
            CorrelationId = "lifecycle-original", EnvelopeJson = JsonSerializer.Serialize(envelope) });
        await db.SaveChangesAsync();
        return (options, await db.Outbox.AsNoTracking().SingleAsync(), clock);
    }

    private static D.DriverOutboxStore Store(DbContextOptions<D.DriverDbContext> options, Clock clock) =>
        new(options, clock, new(3, TimeSpan.FromSeconds(15), TimeSpan.FromSeconds(1)));

    private async Task ReplayAsync(DbContextOptions<D.DriverDbContext> options, D.DriverOutboxRecord original, Clock clock, IChannel sink)
    {
        clock.Now += TimeSpan.FromSeconds(40);
        await using var publisher = new P(fixture.Settings);
        Assert.True(await new DM.DriverOutboxRelay(Store(options, clock), publisher, fixture.Settings, O.EnvironmentName, clock).RunOnceAsync());
        await using var db = new D.DriverDbContext(options);
        var final = await db.Outbox.SingleAsync();
        Assert.Equal("SENT", final.DeliveryState); Assert.Equal(2, final.AttemptCount);
        Assert.Equal(original.EnvelopeJson, final.EnvelopeJson); Assert.Equal(original.MessageId, final.MessageId);
        for (var index = 0; index < 2; index++)
        {
            var received = await sink.BasicGetAsync(fixture.Settings.Exchange, true);
            Assert.NotNull(received); Assert.Equal(original.MessageId.ToString("D"), received.BasicProperties.MessageId);
            using var body = JsonDocument.Parse(received.Body);
            using var persisted = JsonDocument.Parse(original.EnvelopeJson);
            Assert.True(JsonElement.DeepEquals(persisted.RootElement, body.RootElement));
        }
        Assert.Null(await sink.BasicGetAsync(fixture.Settings.Exchange, true));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task LostRealAckOrConnectionRetiresBeforeSameIdentityReplay(bool disconnect)
    {
        var (options, original, clock) = await SeedAsync();
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var proxy = new RelayAckProxy(fixture.Settings, disconnect);
        var settings = fixture.Settings with { Host = "127.0.0.1", Port = proxy.Port };
        await using var publisher = new P(settings);
        var relay = new DM.DriverOutboxRelay(Store(options, clock), publisher, settings, O.EnvironmentName, clock);
        var active = relay.RunOnceAsync(); await proxy.Ack.Task.WaitAsync(TimeSpan.FromSeconds(12));
        var watch = Stopwatch.StartNew();
        Assert.True(await active.WaitAsync(TimeSpan.FromSeconds(settings.PublishSeconds + settings.CleanupSeconds)));
        Console.WriteLine($"lost-ack disconnect={disconnect} completionAfterAck={watch.Elapsed.TotalSeconds:F3}");
        Assert.Equal("Unknown", relay.Status); Assert.True(publisher.Retirement.IsCompletedSuccessfully);
        await using (var db = new D.DriverDbContext(options))
        {
            var leased = await db.Outbox.SingleAsync(); Assert.Equal("LEASED", leased.DeliveryState); Assert.Null(leased.ConfirmedAt);
        }
        await ReplayAsync(options, original, clock, channel);
    }

    [Fact]
    public async Task CancellationAndConcurrentDisposalShareOneOwnedDrain()
    {
        var (options, original, clock) = await SeedAsync();
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var proxy = new RelayAckProxy(fixture.Settings);
        var settings = fixture.Settings with { Host = "127.0.0.1", Port = proxy.Port };
        await using var publisher = new P(settings); using var cancel = new CancellationTokenSource();
        var active = new DM.DriverOutboxRelay(Store(options, clock), publisher, settings, O.EnvironmentName, clock).RunOnceAsync(cancel.Token);
        await proxy.Ack.Task.WaitAsync(TimeSpan.FromSeconds(12));
        cancel.Cancel(); var first = publisher.DisposeAsync().AsTask(); var second = publisher.DisposeAsync().AsTask();
        Assert.Same(first, second); Assert.Same(first, publisher.Disposal);
        Assert.False(first.IsCompleted);
        await Assert.ThrowsAsync<ObjectDisposedException>(() => publisher.PublishAsync(JsonSerializer.Deserialize<MessageEnvelopeV1<JsonElement>>(original.EnvelopeJson)!, default));
        await Task.WhenAll(active, first, second).WaitAsync(TimeSpan.FromSeconds(settings.StopSeconds));
        Assert.True(publisher.Retirement.IsCompletedSuccessfully); Assert.True(first.IsCompletedSuccessfully);
        await ReplayAsync(options, original, clock, channel);
    }

    [Theory]
    [InlineData(false, false)]
    [InlineData(true, false)]
    [InlineData(false, true)]
    [InlineData(true, true)]
    public async Task ActualHostsStopTruthfullyDuringWithheldAck(bool matching, bool insufficient)
    {
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var proxy = new RelayAckProxy(fixture.Settings);
        var (driverOptions, driverRow, clock) = await SeedAsync();
        var matchingOptions = await fixture.MatchingAsync();
        var matchingRow = await fixture.TerminalIntentAsync(matchingOptions, clock);
        await using var driverDb = new D.DriverDbContext(driverOptions);
        await using var matchingDb = new M.MatchingDbContext(matchingOptions);
        using var driverHost = new WebApplicationFactory<DriverSvc::Program>().WithWebHostBuilder(b => Configure(b, false));
        using var matchingHost = new WebApplicationFactory<MatchingSvc::Program>().WithWebHostBuilder(b => Configure(b, true));
        var services = matching ? matchingHost.Services : driverHost.Services;
        var worker = matching ? (BackgroundService)services.GetServices<IHostedService>().OfType<MM.MatchingOutboxWorker>().Single()
            : services.GetServices<IHostedService>().OfType<DM.DriverOutboxWorker>().Single();
        var actualHost = services.GetRequiredService<IHost>();
        // TestServer disposes its service provider during host stop; retain observations beforehand.
        var driverPublisher = matching ? null : Assert.IsType<P>(services.GetRequiredService<DriverSvc::MemberB.Outbox.IIsolatedRelayPublisher>());
        var matchingPublisher = matching ? Assert.IsType<MatchingSvc::MemberB.Outbox.IsolatedRelayPublisher>(services.GetRequiredService<MatchingSvc::MemberB.Outbox.IIsolatedRelayPublisher>()) : null;
        var driverHealth = matching ? null : services.GetRequiredService<DriverSvc::MemberB.Outbox.IsolatedRelayHealth>();
        var matchingHealth = matching ? services.GetRequiredService<MatchingSvc::MemberB.Outbox.IsolatedRelayHealth>() : null;
        await proxy.Ack.Task.WaitAsync(TimeSpan.FromSeconds(12));
        using var stop = new CancellationTokenSource(TimeSpan.FromSeconds(insufficient ? 3 : fixture.Settings.StopSeconds));
        var watch = Stopwatch.StartNew();
        if (insufficient)
        {
            var error = await Record.ExceptionAsync(() => actualHost.StopAsync(stop.Token));
            Assert.NotNull(error);
            Assert.True(error is OperationCanceledException || error is AggregateException aggregate &&
                aggregate.InnerExceptions.Any(e => e is OperationCanceledException), error.ToString());
            Assert.False(worker.ExecuteTask!.IsCompleted);
            Assert.Equal("stop-incomplete", matching ? matchingHealth!.Status : driverHealth!.Status);
        }
        else
        {
            await actualHost.StopAsync(stop.Token);
            Assert.True(worker.ExecuteTask!.IsCompletedSuccessfully);
        }
        Console.WriteLine($"host matching={matching} insufficient={insufficient} stopSeconds={watch.Elapsed.TotalSeconds:F3} completed={worker.ExecuteTask!.IsCompleted}");
        await worker.ExecuteTask!.WaitAsync(TimeSpan.FromSeconds(fixture.Settings.StopSeconds));
        Assert.True(worker.ExecuteTask.IsCompletedSuccessfully);
        if (matching)
        {
            var p = matchingPublisher!;
            Assert.True(p.Disposal!.IsCompletedSuccessfully); Assert.True(p.Retirement.IsCompletedSuccessfully);
            var row = await matchingDb.MatchingOutbox.AsNoTracking().SingleAsync();
            Assert.Equal("LEASED", row.DeliveryState); Assert.Null(row.ConfirmedAt); Assert.Equal(matchingRow.EnvelopeJson, row.EnvelopeJson);
        }
        else
        {
            var p = driverPublisher!;
            Assert.True(p.Disposal!.IsCompletedSuccessfully); Assert.True(p.Retirement.IsCompletedSuccessfully);
            var row = await driverDb.Outbox.AsNoTracking().SingleAsync();
            Assert.Equal("LEASED", row.DeliveryState); Assert.Null(row.ConfirmedAt); Assert.Equal(driverRow.EnvelopeJson, row.EnvelopeJson);
        }

        void Configure(IWebHostBuilder builder, bool isMatching)
        {
            fixture.ConfigureHost(builder, isMatching ? "MatchingDatabase" : "DriverDatabase",
                (isMatching ? matchingDb.Database : driverDb.Database).GetConnectionString()!,
                isMatching ? ["MatchingFailed"] : fixture.Settings.ApprovedEvents);
            builder.UseSetting("IsolatedOutboxRelay:Host", "127.0.0.1");
            builder.UseSetting("IsolatedOutboxRelay:Port", proxy.Port.ToString());
        }
    }

    [Fact]
    public async Task LateRetirementCannotSettleReclaimedLease()
    {
        var (options, original, clock) = await SeedAsync();
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var proxy = new RelayAckProxy(fixture.Settings);
        var settings = fixture.Settings with { Host = "127.0.0.1", Port = proxy.Port };
        await using var publisher = new P(settings); using var cancel = new CancellationTokenSource();
        var relay = new DM.DriverOutboxRelay(Store(options, clock), publisher, settings, O.EnvironmentName, clock);
        var active = relay.RunOnceAsync(cancel.Token); await proxy.Ack.Task.WaitAsync(TimeSpan.FromSeconds(12));
        await using var db = new D.DriverDbContext(options);
        var old = await db.Outbox.AsNoTracking().SingleAsync();
        cancel.Cancel(); Assert.False(active.IsCompleted);
        await ReplayAsync(options, original, clock, channel);
        Assert.False(active.IsCompleted); // recovery completed while old owner was still retiring
        Assert.True(await active.WaitAsync(TimeSpan.FromSeconds(settings.StopSeconds)));
        Assert.False(await Store(options, clock).SettleAsync(old.MessageId, old.WorkerId!, old.LeaseToken!.Value, PublishOutcome.Confirmed, null));
        var final = await db.Outbox.AsNoTracking().SingleAsync(); Assert.Equal("SENT", final.DeliveryState); Assert.Equal(2, final.AttemptCount);
    }

    [Fact]
    public async Task ProcessDeathBeforeConfirmRetainsOriginalDurableIntent()
    {
        var (options, original, clock) = await SeedAsync();
        var sink = await fixture.SinkAsync(); await using var connection = sink.Connection; await using var channel = sink.Channel;
        await using var proxy = new RelayAckProxy(fixture.Settings);
        var settings = fixture.Settings with { Host = "127.0.0.1", Port = proxy.Port };
        await using var db = new D.DriverDbContext(options);
        var start = new ProcessStartInfo("dotnet", "/repo/backend/src/Services/Driver/bin/Release/net10.0/Driver.dll")
            { UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true };
        start.Environment["ASPNETCORE_ENVIRONMENT"] = O.EnvironmentName;
        start.Environment["ASPNETCORE_URLS"] = "http://127.0.0.1:0";
        start.Environment["ConnectionStrings__DriverDatabase"] = db.Database.GetConnectionString();
        foreach (var property in JsonSerializer.SerializeToElement(settings).EnumerateObject())
        {
            if (property.Value.ValueKind == JsonValueKind.Array)
            {
                var index = 0;
                foreach (var value in property.Value.EnumerateArray()) start.Environment[$"IsolatedOutboxRelay__{property.Name}__{index++}"] = value.GetString();
            }
            else start.Environment["IsolatedOutboxRelay__" + property.Name] = property.Value.ToString();
        }
        using var process = Process.Start(start)!;
        var output = process.StandardOutput.ReadToEndAsync(); var errors = process.StandardError.ReadToEndAsync();
        try
        {
            await proxy.Ack.Task.WaitAsync(TimeSpan.FromSeconds(12));
            Assert.Equal("LEASED", (await db.Outbox.AsNoTracking().SingleAsync()).DeliveryState);
            process.Kill(entireProcessTree: true); await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(5));
            await ReplayAsync(options, original, clock, channel);
        }
        finally
        {
            if (!process.HasExited) { process.Kill(entireProcessTree: true); await process.WaitForExitAsync(); }
            await output; await errors;
        }
    }

    [Theory]
    [InlineData(6, 30)]
    [InlineData(15, 10)]
    public void ImpossibleCleanupOrStopBudgetIsRejected(int cleanup, int stop) =>
        Assert.Throws<InvalidOperationException>(() => (fixture.Settings with { CleanupSeconds = cleanup, StopSeconds = stop })
            .Validate(O.EnvironmentName, DM.DriverRelayEligibility.OwnedEvents));
}
