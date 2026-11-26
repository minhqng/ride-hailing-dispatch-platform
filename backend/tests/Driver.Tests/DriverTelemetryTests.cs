using System.Diagnostics.Metrics;
using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Tests;

/// <summary>
/// Serialized collection so a process-wide MeterListener observes only this
/// suite's Driver metrics. Real PostgreSQL proves the production transition;
/// the listener proves the metric family and bounded tags emitted there.
/// </summary>
[CollectionDefinition(Name, DisableParallelization = true)]
public sealed class DriverObservabilityCollection : ICollectionFixture<DriverPostgresFixture>
{
    public const string Name = "driver-observability";
}

[Collection(DriverObservabilityCollection.Name)]
public sealed class DriverTelemetryTests(DriverPostgresFixture pg)
{
    private static readonly string[] AllowedReserveTags = ["outcome", "reason"];

    [Theory]
    [InlineData("start")]
    [InlineData("stop")]
    [InlineData("log")]
    public async Task Throwing_activity_or_logger_cannot_change_committed_outcome(string failure)
    {
        using var listener = new System.Diagnostics.ActivityListener
        {
            ShouldListenTo = source => source.Name == DriverTelemetry.Name,
            Sample = (ref System.Diagnostics.ActivityCreationOptions<System.Diagnostics.ActivityContext> _) => System.Diagnostics.ActivitySamplingResult.AllData,
            ActivityStarted = _ => { if (failure == "start") throw new InvalidOperationException("test-start-observer"); },
            ActivityStopped = _ => { if (failure == "stop") throw new InvalidOperationException("test-stop-observer"); }
        };
        System.Diagnostics.ActivitySource.AddActivityListener(listener);
        var options = pg.PgOptions();
        var driver = Unique("activity-fault");
        await DriverSeed.SeedAvailableAsync(options, driver, 3);
        var reservation = Guid.NewGuid();
        var trip = Guid.NewGuid();
        var service = new ReserveDriverService(options, DriverBuilders.Clock(), DriverBuilders.DeferredProjection(),
            failure == "log" ? new ThrowingLogger<ReserveDriverService>() : null);
        Assert.IsType<ReserveDriverOutcome.Reserved>(await service.ReserveAsync(new(driver, trip, reservation, 3)));
        Assert.Equal(reservation, (await DriverSeed.LoadAsync(options, driver))!.ReservationId);
        await using var db = new DriverDbContext(options);
        Assert.Equal(1, await db.ReservationHistory.CountAsync(h => h.DriverId == driver));
        Assert.IsType<QueryReservationOutcome.CurrentlyOwned>(await new QueryReservationOutcomeService(options,
            new ThrowingLogger<QueryReservationOutcomeService>()).QueryAsync(new(driver, trip, reservation)));
        Assert.IsType<ReleaseDriverOutcome.Released>(await new ReleaseDriverService(options, DriverBuilders.Clock(),
            DriverBuilders.DeferredProjection(), new ThrowingLogger<ReleaseDriverService>()).ReleaseAsync(new(driver, trip, reservation)));
        Assert.Equal(DriverRowStatuses.Available, (await DriverSeed.LoadAsync(options, driver))!.Status);
    }

    private sealed class ThrowingLogger<T> : Microsoft.Extensions.Logging.ILogger<T>
    {
        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;
        public bool IsEnabled(Microsoft.Extensions.Logging.LogLevel level) => true;
        public void Log<TState>(Microsoft.Extensions.Logging.LogLevel level, Microsoft.Extensions.Logging.EventId id,
            TState state, Exception? exception, Func<TState, Exception?, string> formatter) =>
            throw new InvalidOperationException("test-log-observer");
    }

    [Fact]
    public async Task Throwing_metric_listener_cannot_change_committed_reserve_or_release()
    {
        var options = pg.PgOptions();
        var driver = Unique("throwing-observer");
        await DriverSeed.SeedAvailableAsync(options, driver, 3);
        var trip = Guid.NewGuid();
        var reservation = Guid.NewGuid();
        var observed = new List<string>();
        using var listener = new MeterListener();
        listener.InstrumentPublished = (instrument, owner) =>
        {
            if (instrument.Meter.Name == DriverTelemetry.Name) owner.EnableMeasurementEvents(instrument);
        };
        listener.SetMeasurementEventCallback<long>((instrument, value, tags, state) =>
        {
            observed.Add(instrument.Name);
            throw new InvalidOperationException("synchronous-test-observer");
        });
        listener.Start();
        Assert.IsType<ReserveDriverOutcome.Reserved>(await DriverBuilders.Service(options)
            .ReserveAsync(DriverBuilders.Reserve(driver, trip, reservation, 3)));
        var reserved = await DriverSeed.LoadAsync(options, driver);
        Assert.Equal(reservation, reserved!.ReservationId);
        await using (var db = new DriverDbContext(options))
            Assert.Equal(1, await db.ReservationHistory.CountAsync(h => h.DriverId == driver));
        Assert.IsType<ReleaseDriverOutcome.Released>(await DriverBuilders.ReleaseService(options)
            .ReleaseAsync(new(driver, trip, reservation)));
        var released = await DriverSeed.LoadAsync(options, driver);
        Assert.Equal(DriverRowStatuses.Available, released!.Status);
        Assert.Null(released.ReservationId);
        Assert.Equal(new[] { "reserve_success_total", "release_success_total" }, observed);
        await Assert.ThrowsAsync<ArgumentNullException>(() => DriverBuilders.Service(options).ReserveAsync(null!));
    }

    [Fact]
    public async Task Confirmed_reservation_increments_success_only()
    {
        using var probe = new MetricProbe(DriverTelemetry.Name);
        var options = pg.PgOptions();
        var driver = Unique("success");
        await DriverSeed.SeedAvailableAsync(options, driver, 3);
        var trip = Guid.NewGuid();
        var reservation = Guid.NewGuid();

        var outcome = await DriverBuilders.Service(options)
            .ReserveAsync(DriverBuilders.Reserve(driver, trip, reservation, 3));

        Assert.IsType<ReserveDriverOutcome.Reserved>(outcome);
        Assert.Equal(1, probe.Sum("reserve_success_total"));
        Assert.Equal(0, probe.Sum("reserve_conflict_total"));
        Assert.Equal(0, probe.Sum("reserve_unknown_total"));
        Assert.Single(probe.For("reserve_success_total"));
        Assert.Equal("reserved", probe.For("reserve_success_total")[0].Tag("outcome"));
        probe.AssertBoundedTags("reserve_success_total", AllowedReserveTags);
        probe.AssertNoIdentityValues(trip.ToString("D"), reservation.ToString("D"), driver);

        var row = await DriverSeed.LoadAsync(options, driver);
        Assert.Equal(DriverRowStatuses.Reserved, row!.Status);
        Assert.Equal(reservation, row.ReservationId);
    }

    [Fact]
    public async Task Occ_version_conflict_increments_conflict_not_unknown()
    {
        using var probe = new MetricProbe(DriverTelemetry.Name);
        var options = pg.PgOptions();
        var driver = Unique("occ");
        await DriverSeed.SeedAvailableAsync(options, driver, 5);

        var outcome = await DriverBuilders.Service(options)
            .ReserveAsync(DriverBuilders.Reserve(driver, Guid.NewGuid(), Guid.NewGuid(), 4));

        // The production authority persists an exact never-committed decision,
        // so the stable outcome is DefinitivelyRejected("version-conflict").
        var conflict = Assert.IsType<ReserveDriverOutcome.DefinitivelyRejected>(outcome);
        Assert.Equal("version-conflict", conflict.Reason);
        Assert.Equal(1, probe.Sum("reserve_conflict_total"));
        Assert.Equal("version", probe.For("reserve_conflict_total")[0].Tag("reason"));
        Assert.Equal(0, probe.Sum("reserve_success_total"));
        Assert.Equal(0, probe.Sum("reserve_unknown_total"));
        probe.AssertBoundedTags("reserve_conflict_total", AllowedReserveTags);
    }

    [Fact]
    public async Task Unavailable_database_is_unknown_and_never_a_confirmed_outcome()
    {
        using var probe = new MetricProbe(DriverTelemetry.Name);
        var options = new DbContextOptionsBuilder<DriverDbContext>()
            .UseNpgsql("Host=127.0.0.1;Port=1;Database=absent;Username=absent;Password=absent;Timeout=1;Command Timeout=1")
            .Options;

        var outcome = await DriverBuilders.Service(options)
            .ReserveAsync(DriverBuilders.Reserve("unknown-driver", Guid.NewGuid(), Guid.NewGuid(), 0));

        Assert.IsType<ReserveDriverOutcome.DependencyUnavailable>(outcome);
        Assert.Equal(1, probe.Sum("reserve_unknown_total"));
        Assert.Equal("dependency", probe.For("reserve_unknown_total")[0].Tag("reason"));
        Assert.Equal(0, probe.Sum("reserve_success_total"));
        Assert.Equal(0, probe.Sum("reserve_conflict_total"));
        probe.AssertBoundedTags("reserve_unknown_total", AllowedReserveTags);
    }

    [Fact]
    public async Task Stale_release_rejection_is_not_counted_as_success()
    {
        using var probe = new MetricProbe(DriverTelemetry.Name);
        var options = pg.PgOptions();
        var driver = Unique("stale-release");
        var current = Guid.NewGuid();
        var trip = Guid.NewGuid();
        await DriverSeed.SeedReservedAsync(options, driver, 2, current, trip);

        var outcome = await DriverBuilders.ReleaseService(options)
            .ReleaseAsync(DriverBuilders.Release(driver, trip, Guid.NewGuid()));

        Assert.IsType<ReleaseDriverOutcome.StaleReservationConflict>(outcome);
        Assert.Equal(1, probe.Sum("stale_release_rejected_total"));
        Assert.Equal(0, probe.Sum("release_success_total"));
        Assert.Equal(0, probe.Sum("release_unknown_total"));
        probe.AssertBoundedTags("stale_release_rejected_total", ["reason"]);

        var row = await DriverSeed.LoadAsync(options, driver);
        Assert.Equal(DriverRowStatuses.Reserved, row!.Status);
        Assert.Equal(current, row.ReservationId);
    }

    [Fact]
    public async Task Exact_replay_is_labelled_replay_so_logical_success_stays_distinct()
    {
        using var probe = new MetricProbe(DriverTelemetry.Name);
        var options = pg.PgOptions();
        var driver = Unique("replay");
        await DriverSeed.SeedAvailableAsync(options, driver, 1);
        var trip = Guid.NewGuid();
        var reservation = Guid.NewGuid();
        var service = DriverBuilders.Service(options);

        var first = await service.ReserveAsync(DriverBuilders.Reserve(driver, trip, reservation, 1));
        var second = await service.ReserveAsync(DriverBuilders.Reserve(driver, trip, reservation, 1));

        Assert.IsType<ReserveDriverOutcome.Reserved>(first);
        Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(second);
        var success = probe.For("reserve_success_total");
        Assert.Equal(2, success.Count);
        Assert.Equal(new[] { "reserved", "replay" }, success.Select(x => x.Tag("outcome")));
        Assert.Equal(0, probe.Sum("reserve_conflict_total"));
        Assert.Equal(0, probe.Sum("reserve_unknown_total"));
    }

    private static string Unique(string prefix) => $"telemetry-{prefix}-{Guid.NewGuid():N}";
}

/// <summary>Minimal MeterListener capture for assertions in one serialized test.</summary>
internal sealed class MetricProbe : IDisposable
{
    private readonly MeterListener _listener = new();
    private readonly Dictionary<string, List<(double Value, Dictionary<string, string?> Tags)>> _measures = new(StringComparer.Ordinal);
    private readonly Dictionary<string, string?> _units = new(StringComparer.Ordinal);

    public MetricProbe(string meterName)
    {
        _listener.InstrumentPublished = (instrument, owner) =>
        {
            if (instrument.Meter.Name == meterName) owner.EnableMeasurementEvents(instrument);
        };
        _listener.SetMeasurementEventCallback<long>((instrument, value, tags, _) =>
            Record(instrument, value, tags));
        _listener.SetMeasurementEventCallback<int>((instrument, value, tags, _) =>
            Record(instrument, value, tags));
        _listener.SetMeasurementEventCallback<double>((instrument, value, tags, _) =>
            Record(instrument, value, tags));
        _listener.Start();
    }

    private void Record(Instrument instrument, double value, ReadOnlySpan<KeyValuePair<string, object?>> tags)
    {
        if (!_measures.TryGetValue(instrument.Name, out var list))
            _measures[instrument.Name] = list = [];
        var map = new Dictionary<string, string?>(StringComparer.Ordinal);
        foreach (var tag in tags) map[tag.Key] = tag.Value?.ToString();
        list.Add((value, map));
        _units[instrument.Name] = instrument.Unit;
    }

    public long Sum(string instrument) => (long)For(instrument).Sum(x => x.Value);

    public IReadOnlyList<Measurement> For(string instrument) =>
        _measures.TryGetValue(instrument, out var list)
            ? list.Select(x => new Measurement(x.Value, x.Tags)).ToList()
            : [];

    public IEnumerable<string> AllTagValues() => _measures.Values
        .SelectMany(list => list).SelectMany(x => x.Tags.Values).OfType<string>();

    public void AssertBoundedTags(string instrument, string[] allowed) =>
        Assert.All(For(instrument).SelectMany(x => x.Tags.Keys), key => Assert.Contains(key, allowed));

    public void AssertNoIdentityValues(params string[] identities)
    {
        var values = AllTagValues().ToList();
        foreach (var identity in identities)
            Assert.DoesNotContain(identity, values);
    }

    public string? Unit(string instrument) => _units.GetValueOrDefault(instrument);

    public void Dispose() => _listener.Dispose();

    public sealed record Measurement(double Value, IReadOnlyDictionary<string, string?> Tags)
    {
        public string? Tag(string key) => Tags.GetValueOrDefault(key);
    }
}
