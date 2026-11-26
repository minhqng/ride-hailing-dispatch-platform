using System.Globalization;
using Matching.Application;
using Matching.Domain;
using Matching.Infrastructure;
using Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using RideHailing.Messaging;

namespace Matching.Tests;

/// <summary>
/// Serialized collection so a process-wide MeterListener observes only this
/// suite's Matching metrics. Real PostgreSQL is the durable authority and real
/// Redis is the discovery source; the listener proves the emitted families and
/// bounded tags at those actual transitions.
/// </summary>
[CollectionDefinition(Name, DisableParallelization = true)]
public sealed class MatchingObservabilityCollection : ICollectionFixture<MatchingPostgresFixture>
{
    public const string Name = "matching-observability";
}

[Collection(MatchingObservabilityCollection.Name)]
public sealed class MatchingTelemetryTests(MatchingPostgresFixture pg, MatchingRedisFixture redis)
    : IClassFixture<MatchingRedisFixture>
{
    private const double Lat = 10.762;
    private const double Lon = 106.682;
    private readonly ManualTimeProvider clock = new(Slice2Builders.T0);

    private static ProgressiveMatchingPolicy Policy => new("telemetry-test-v1",
        MatchingPolicy.Default with { RadiusMeters = 500, CandidateBudget = 1, MaxDiscoveryScan = 20 },
        MatchingPolicy.Default with { RadiusMeters = 1500, CandidateBudget = 1, MaxDiscoveryScan = 20 },
        MatchingPolicy.Default with { RadiusMeters = 3000, CandidateBudget = 1, MaxDiscoveryScan = 20 });

    private DbContextOptions<MatchingDbContext> Options => new DbContextOptionsBuilder<MatchingDbContext>()
        .UseNpgsql(pg.ConnectionString).Options;

    private static MatchingOrdinaryOptions RunnerOptions => new()
    {
        Enabled = true, PollMilliseconds = 1000, BatchSize = 20, MaxStartsPerPass = 20, PassBudgetSeconds = 30
    };

    private MatchingWorkflowRunner Runner(IDriverReservationAuthority authority) =>
        new(new ProgressiveMatchingService(Options, new CandidateDiscoveryAdapter(redis.Mux), new Permit(), clock),
            new MatchingReservationExecutionService(Options, new MatchingAttemptClaimService(Options, clock),
                authority, new Permit(), clock),
            RunnerOptions);

    private ProgressiveMatchingService Workflow() =>
        new(Options, new CandidateDiscoveryAdapter(redis.Mux), new Permit(), clock);

    private async Task<Guid> AcceptedAsync()
    {
        await redis.FlushAsync();
        var trip = Guid.NewGuid();
        var message = new MessageEnvelopeV1<RideRequested>(Guid.NewGuid(), "RideRequested", 1,
            Slice2Builders.T0, "telemetry-correlation", "create-ride", trip.ToString("D"), 1,
            new(trip, 0, Lat, Lon));
        var outcome = await new RideRequestedIntakeService(Options, Policy, clock).AcceptAsync(message);
        Assert.True(outcome.AckEligible);
        return trip;
    }

    private async Task SeedDriverAsync(string driver, double northMeters, int ageSeconds = 10)
    {
        await redis.Db.GeoAddAsync(CandidateDiscoveryAdapter.CandidatesGeoKey, Lon,
            Lat + northMeters / 111320, driver);
        await redis.Db.HashSetAsync(CandidateDiscoveryAdapter.MetaKey(driver),
        [
            new("derivedStatus", "AVAILABLE"), new("aggregateVersion", "7"),
            new("capturedAt", Slice2Builders.T0.UtcDateTime.AddSeconds(-ageSeconds)
                .ToString("O", CultureInfo.InvariantCulture))
        ]);
    }

    [Fact]
    public async Task Throwing_observers_cannot_interrupt_stage_attempt_reconciliation_or_finalization()
    {
        var trip = await AcceptedAsync();
        await SeedDriverAsync("throwing-matching", 100);
        var observations = new List<string>();
        using var listener = new System.Diagnostics.Metrics.MeterListener();
        listener.InstrumentPublished = (instrument, owner) =>
        {
            if (instrument.Meter.Name == MatchingTelemetry.Name) owner.EnableMeasurementEvents(instrument);
        };
        void Fail(string instrument) { observations.Add(instrument); throw new InvalidOperationException("synchronous-test-observer"); }
        listener.SetMeasurementEventCallback<long>((i, v, t, s) => Fail(i.Name));
        listener.SetMeasurementEventCallback<int>((i, v, t, s) => Fail(i.Name));
        listener.SetMeasurementEventCallback<double>((i, v, t, s) => Fail(i.Name));
        listener.Start();
        var authority = new ScriptedAuthority();
        var first = await Runner(authority).RunOnceAsync(trip, 0);
        Assert.Equal(MatchingPassKind.Waiting, first.Kind);
        var diagnostic = await new MatchingRecoveryDiagnostics(Options).InspectDetailedAsync(trip, 0);
        Assert.True(diagnostic!.UnknownOutcome);
        Assert.Equal("required", Assert.Single(diagnostic.Attempts).Reconciliation);
        var unknown = Assert.Single((await Workflow().InspectAsync(trip, 0))!.Attempts);
        Assert.Equal(MatchingAttemptStatuses.Unknown, unknown.Status);
        authority.Query = id => new ReservationQueryReply.CurrentlyOwned(id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion + 1);
        Assert.Equal(MatchingPassKind.Progressed, (await Runner(authority).RunOnceAsync(trip, 0)).Kind);
        var final = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("RESERVED", final.RoundStatus);
        Assert.Equal(unknown.ReservationId, Assert.Single(final.Attempts).ReservationId);
        Assert.Equal(MatchingAttemptStatuses.Reserved, final.Attempts[0].Status);
        Assert.Single(authority.Reserves);
        Assert.Single(authority.Queries);
        Assert.Contains("matching_candidate_count", observations);
        Assert.Contains("matching_attempt_total", observations);
        Assert.Contains("reserve_reconcile_total", observations);
        Assert.Equal(1, observations.Count(n => n == "matching_attempt_total"));
        var conclusive = await new MatchingRecoveryDiagnostics(Options).InspectDetailedAsync(trip, 0);
        Assert.False(conclusive!.UnknownOutcome);
        Assert.Equal("conclusive-success", Assert.Single(conclusive.Attempts).Reconciliation);
        Assert.Null(await new MatchingRecoveryDiagnostics(Options).InspectDetailedAsync(Guid.NewGuid(), 0));
    }

    [Fact]
    public async Task Reserve_attempt_records_candidate_duration_and_geo_metrics_without_identity_labels()
    {
        var spans = new List<System.Diagnostics.Activity>();
        using var activities = new System.Diagnostics.ActivityListener
        {
            ShouldListenTo = source => source.Name == MatchingTelemetry.Name,
            Sample = (ref System.Diagnostics.ActivityCreationOptions<System.Diagnostics.ActivityContext> _) => System.Diagnostics.ActivitySamplingResult.AllData,
            ActivityStopped = spans.Add
        };
        System.Diagnostics.ActivitySource.AddActivityListener(activities);
        using var probe = new MetricProbe(MatchingTelemetry.Name);
        var trip = await AcceptedAsync();
        await SeedDriverAsync("telemetry-near", 100);
        var authority = new ScriptedAuthority
        {
            Reserve = id => new ReservationReserveReply.Reserved(
                id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion + 1)
        };

        var pass = await Runner(authority).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Progressed, pass.Kind);
        var candidate = Assert.Single(probe.For("matching_candidate_count"));
        Assert.Equal(1, (int)candidate.Value);
        Assert.Equal("S0", candidate.Tag("stage"));
        var attempt = Assert.Single(probe.For("matching_attempt_total"));
        Assert.Equal("reserved", attempt.Tag("outcome"));
        Assert.Equal("start", attempt.Tag("phase"));
        Assert.Equal(0, probe.Sum("reserve_reconcile_total"));
        Assert.Equal(0, probe.Sum("matching_no_driver_total"));
        var duration = Assert.Single(probe.For("matching_duration"));
        Assert.True(duration.Value > 0);
        var geo = Assert.Single(probe.For("redis_geo_query_duration"));
        Assert.True(geo.Value >= 0);
        Assert.Equal("ok", geo.Tag("outcome"));
        probe.AssertBoundedTags("matching_attempt_total", ["outcome", "phase"]);
        probe.AssertBoundedTags("matching_candidate_count", ["stage"]);
        probe.AssertNoIdentityValues(trip.ToString("D"), "telemetry-near");

        var state = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("RESERVED", state.RoundStatus);
        var candidateEvent = Assert.Single(spans.SelectMany(s => s.Events), e => e.Name == "matching.candidate");
        Assert.Equal("S0", candidateEvent.Tags.Single(t => t.Key == "stage").Value);
        Assert.IsType<double>(candidateEvent.Tags.Single(t => t.Key == "candidateDistance").Value);
        Assert.Equal(10d, candidateEvent.Tags.Single(t => t.Key == "candidateAge").Value);
        Assert.Equal("S0", Assert.Single(spans, s => s.OperationName == "matching.attempt").GetTagItem("stage"));
    }

    [Fact]
    public async Task Unknown_reserve_is_reconciled_once_without_a_second_reserve_or_duplicate_attempt()
    {
        using var probe = new MetricProbe(MatchingTelemetry.Name);
        var trip = await AcceptedAsync();
        await SeedDriverAsync("telemetry-unknown", 100);
        var authority = new ScriptedAuthority
        {
            Reserve = _ => new ReservationReserveReply.DependencyUnavailable("degraded:driver-reserve-timeout")
        };

        var first = await Runner(authority).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Waiting, first.Kind);
        var state = (await Workflow().InspectAsync(trip, 0))!;
        var unknown = Assert.Single(state.Attempts);
        Assert.Equal(MatchingAttemptStatuses.Unknown, unknown.Status);
        Assert.Equal(1, probe.Sum("matching_attempt_total"));
        Assert.Equal("unknown", probe.For("matching_attempt_total")[0].Tag("outcome"));
        Assert.Equal(0, probe.Sum("reserve_reconcile_total"));

        authority.Query = id => new ReservationQueryReply.CurrentlyOwned(
            id.DriverId, id.TripId, id.ReservationId, id.ObservedDriverVersion + 1);
        var second = await Runner(authority).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Progressed, second.Kind);
        Assert.Contains("reconcile", second.Reason);
        Assert.Equal(1, probe.Sum("reserve_reconcile_total"));
        Assert.Equal(1, probe.Sum("matching_attempt_total"));
        Assert.Single(authority.Reserves);
        Assert.Single(authority.Queries);
        var reconciled = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal(MatchingAttemptStatuses.Reserved, Assert.Single(reconciled.Attempts).Status);
        Assert.Equal(unknown.ReservationId, Assert.Single(reconciled.Attempts).ReservationId);
    }

    [Fact]
    public async Task No_driver_and_stale_candidate_counts_are_meaningful()
    {
        using var probe = new MetricProbe(MatchingTelemetry.Name);
        var trip = await AcceptedAsync();
        // Freshness threshold is 60 s: this candidate is discovered but excluded.
        await SeedDriverAsync("telemetry-stale", 100, ageSeconds: 3600);

        var pass = await Runner(new ScriptedAuthority()).RunOnceAsync(trip, 0);

        Assert.Equal(MatchingPassKind.Terminal, pass.Kind);
        Assert.Equal("no-driver", pass.Reason);
        Assert.Equal(1, probe.Sum("matching_no_driver_total"));
        Assert.True(probe.Sum("matching_stale_candidate_total") >= 1);
        Assert.All(probe.For("matching_candidate_count"), measure => Assert.Equal(0, (int)measure.Value));
        var state = (await Workflow().InspectAsync(trip, 0))!;
        Assert.Equal("NO_DRIVER", state.RoundStatus);
    }

    private sealed class Permit : ICandidateStartGate
    {
        public Task<CandidateStartVerdict> CheckAsync(Guid tripId, int matchingRound, CancellationToken ct) =>
            Task.FromResult(CandidateStartVerdict.Permitted);
    }

    private sealed class ScriptedAuthority : IDriverReservationAuthority
    {
        public Func<ClaimedAttempt, ReservationReserveReply>? Reserve { get; set; }
        public Func<ClaimedAttempt, ReservationQueryReply>? Query { get; set; }
        public List<ClaimedAttempt> Reserves { get; } = [];
        public List<ClaimedAttempt> Queries { get; } = [];

        public Task<ReservationReserveReply> ReserveAsync(ClaimedAttempt identity, CancellationToken ct)
        {
            Reserves.Add(identity);
            return Task.FromResult(Reserve?.Invoke(identity)
                ?? new ReservationReserveReply.DependencyUnavailable("not-scripted"));
        }

        public Task<ReservationQueryReply> QueryAsync(ClaimedAttempt identity, CancellationToken ct)
        {
            Queries.Add(identity);
            return Task.FromResult(Query?.Invoke(identity)
                ?? new ReservationQueryReply.NotObserved(identity.DriverId, identity.TripId, identity.ReservationId));
        }
    }
}

/// <summary>Minimal MeterListener capture for assertions in one serialized test.</summary>
internal sealed class MetricProbe : IDisposable
{
    private readonly System.Diagnostics.Metrics.MeterListener _listener = new();
    private readonly Dictionary<string, List<(double Value, Dictionary<string, string?> Tags)>> _measures = new(StringComparer.Ordinal);

    public MetricProbe(string meterName)
    {
        _listener.InstrumentPublished = (instrument, owner) =>
        {
            if (instrument.Meter.Name == meterName) owner.EnableMeasurementEvents(instrument);
        };
        _listener.SetMeasurementEventCallback<long>((instrument, value, tags, _) => Record(instrument.Name, value, tags));
        _listener.SetMeasurementEventCallback<int>((instrument, value, tags, _) => Record(instrument.Name, value, tags));
        _listener.SetMeasurementEventCallback<double>((instrument, value, tags, _) => Record(instrument.Name, value, tags));
        _listener.Start();
    }

    private void Record(string name, double value, ReadOnlySpan<KeyValuePair<string, object?>> tags)
    {
        if (!_measures.TryGetValue(name, out var list)) _measures[name] = list = [];
        var map = new Dictionary<string, string?>(StringComparer.Ordinal);
        foreach (var tag in tags) map[tag.Key] = tag.Value?.ToString();
        list.Add((value, map));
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

    public void Dispose() => _listener.Dispose();

    public sealed record Measurement(double Value, IReadOnlyDictionary<string, string?> Tags)
    {
        public string? Tag(string key) => Tags.GetValueOrDefault(key);
    }
}
