using System.Diagnostics.Metrics;
using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// docs/05A §16 A-W12-02: bounded, PII-free Trip observability.
//
// Tag policy: only workflow vocabulary (state/step/status) may become a metric
// dimension. Raw Rider/Driver identity, operation keys, coordinates, address
// text and the PickupChallenge PIN are never attached - they are either
// sensitive or unbounded, and belong in logs/traces, not metric dimensions.
//
// The three gauges read Trip-owned PostgreSQL state through the same
// TripDbContext the service serves traffic from. Instruments are process-global
// while the host service provider is per-host, so registration keeps the most
// recent provider and binds the callbacks exactly once. Every observation fails
// soft: a scrape during startup, migration or an outage reports nothing rather
// than inventing a value or disturbing request traffic.
public static class TripTelemetry
{
    public const string MeterName = "RideHailing.Trip";

    private static readonly Meter Meter = new(MeterName, "1.0.0");

    private static readonly Counter<long> TripCreated = Meter.CreateCounter<long>(
        "trip_created_total", unit: "trips",
        description: "Trips durably created by CreateRide (new logical ride, replay excluded).");

    // status is a closed vocabulary: stale_version, concurrency_conflict,
    // intent_race, deadlock, version_conflict, state_conflict, active_trip.
    private static readonly Counter<long> TransitionRejected = Meter.CreateCounter<long>(
        "trip_transition_rejected_total", unit: "transitions",
        description: "Trip mutations rejected by optimistic concurrency or illegal state.");

    private static readonly Counter<long> TripCancelled = Meter.CreateCounter<long>(
        "trip_cancelled_total", unit: "trips",
        description: "Rider cancellations durably committed before start.");

    private static readonly Counter<long> SagaCompensation = Meter.CreateCounter<long>(
        "saga_compensation_total", unit: "sagas",
        description: "Trip sagas whose compensation reached a durable COMPENSATED commit.");

    private static readonly Counter<long> RescueStarted = Meter.CreateCounter<long>(
        "rescue_started_total", unit: "rescues",
        description: "Ride Rescue commands durably committed (replay excluded).");

    private static readonly Counter<long> RescueCompleted = Meter.CreateCounter<long>(
        "rescue_completed_total", unit: "rescues",
        description: "Ride Rescue replacement rounds opened by a durable commit.");

    private static IServiceProvider? _serviceProvider;
    private static int _gaugesRegistered;

    // Called once from Program.cs after the host is built. Safe to call again
    // from test hosts: the provider is refreshed, the instruments bind once.
    public static void RegisterMetrics(IServiceProvider services)
    {
        ArgumentNullException.ThrowIfNull(services);
        Volatile.Write(ref _serviceProvider, services);
        if (Interlocked.Exchange(ref _gaugesRegistered, 1) == 1) return;

        Meter.CreateObservableGauge("saga_active_by_step", ObserveActiveSagasByStep,
            unit: "sagas", description: "Non-terminal Trip sagas grouped by current workflow step.");
        Meter.CreateObservableGauge("outbox_pending_count", ObserveOutboxPendingCount,
            unit: "messages", description: "Trip outbox rows still PENDING.");
        Meter.CreateObservableGauge("outbox_oldest_pending_age", ObserveOutboxOldestPendingAgeSeconds,
            unit: "s", description: "Age in seconds of the oldest PENDING Trip outbox row.");
    }

    public static void RecordTripCreated() => TripCreated.Add(1);

    public static void RecordTransitionRejected(string status) => TransitionRejected.Add(1,
        new KeyValuePair<string, object?>("status", status));

    public static void RecordTripCancelled() => TripCancelled.Add(1);

    public static void RecordSagaCompensation() => SagaCompensation.Add(1);

    public static void RecordRescueStarted() => RescueStarted.Add(1);

    public static void RecordRescueCompleted() => RescueCompleted.Add(1);

    private static IEnumerable<Measurement<long>> ObserveActiveSagasByStep()
    {
        if (!TryRead(db => db.Sagas.AsNoTracking()
                .Where(x => x.Status != "SUCCEEDED" && x.Status != "COMPENSATED")
                .GroupBy(x => x.CurrentStep)
                .Select(g => new { Step = g.Key, Count = g.LongCount() })
                .ToList(), out var rows))
            return Array.Empty<Measurement<long>>();

        return rows.Select(row => new Measurement<long>(
            row.Count, new KeyValuePair<string, object?>("step", row.Step)));
    }

    private static IEnumerable<Measurement<long>> ObserveOutboxPendingCount()
    {
        if (!TryRead(db => db.Outbox.AsNoTracking().LongCount(x => x.Status == "PENDING"), out var count))
            return Array.Empty<Measurement<long>>();

        return [new Measurement<long>(count)];
    }

    private static IEnumerable<Measurement<double>> ObserveOutboxOldestPendingAgeSeconds()
    {
        if (!TryRead(db => db.Outbox.AsNoTracking()
                .Where(x => x.Status == "PENDING")
                .Min(x => (DateTime?)x.OccurredAt), out var oldest))
            return Array.Empty<Measurement<double>>();

        var age = oldest is null ? 0d : Math.Max(0d, (DateTime.UtcNow - oldest.Value).TotalSeconds);
        return [new Measurement<double>(age)];
    }

    // Query is materialized inside the scope; callers only receive plain values.
    private static bool TryRead<T>(Func<TripDbContext, T> read, out T value)
    {
        value = default!;
        var services = Volatile.Read(ref _serviceProvider);
        if (services is null) return false;

        try
        {
            using var scope = services.CreateScope();
            var options = scope.ServiceProvider.GetService<DbContextOptions<TripDbContext>>();
            if (options is null) return false;

            using var db = new TripDbContext(options);
            value = read(db);
            return true;
        }
        catch
        {
            // Metrics must never turn a scrape into a service fault.
            return false;
        }
    }
}
