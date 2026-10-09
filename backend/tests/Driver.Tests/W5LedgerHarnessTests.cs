extern alias MatchingSvc;

using Driver.Application;
using Driver.Infrastructure.Persistence;
using MatchingApplication = MatchingSvc::Matching.Application;
using MatchingDomain = MatchingSvc::Matching.Domain;
using MatchingInfra = MatchingSvc::Matching.Infrastructure;
using MatchingPersist = MatchingSvc::Matching.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

// TEST-ONLY W5 attempt-ledger harness boundary (W6 §27, B-W06-11 input).
// Proves the identities that feed the Driver reservation come verbatim from
// the persisted W5 Matching attempt ledger
// (MatchingRoundOutcome.CanonicalRound.Attempts): driverId, tripId,
// reservationId, observedDriverVersion.
//
// Boundary rules (enforced here, not just documented):
// - production Driver code never references Matching (and vice versa);
//   only THIS test file touches both assemblies, and it performs no
//   production cross-service DB access (each service uses its own database
//   and its own DbContext; the only bridge is in-memory stable values);
// - the snapshot JSON is never read as the workflow ledger;
// - no new reservationId is minted on retry of the existing attempt;
// - Matching state stays frozen: no IN_FLIGHT/RESERVED/REJECTED/UNKNOWN
//   transition, no round advance, no snapshot rewrite.
[Collection(DriverPostgresCollection.Name)]
public sealed class W5LedgerHarnessTests
{
    private readonly DriverPostgresFixture _pg;

    public W5LedgerHarnessTests(DriverPostgresFixture pg)
    {
        _pg = pg;
    }

    private sealed class HarnessDiscoverySource : MatchingInfra.ICandidateDiscoverySource
    {
        private readonly MatchingInfra.DiscoveryOutcome _outcome;

        public HarnessDiscoverySource(MatchingInfra.DiscoveryOutcome outcome)
        {
            _outcome = outcome;
        }

        public Task<MatchingInfra.DiscoveryOutcome> DiscoverAsync(
            double latitude,
            double longitude,
            MatchingDomain.MatchingPolicy policy,
            DateTime evaluatedAtUtc,
            CancellationToken ct = default) => Task.FromResult(_outcome);
    }

    private sealed class FrozenClock : TimeProvider
    {
        private readonly DateTimeOffset _now;

        public FrozenClock(DateTimeOffset now)
        {
            _now = now;
        }

        public override DateTimeOffset GetUtcNow() => _now;
    }

    [Fact]
    public async Task LedgerAttempt_FeedsDriverReservationVerbatim_AndFreezesMatchingState()
    {
        var evaluatedAt = new DateTimeOffset(2026, 10, 9, 12, 0, 0, TimeSpan.Zero);
        var driverOptions = _pg.PgOptions();
        const string driverId = "W6-HARNESS-D1";
        const int driverVersion = 7;
        await DriverSeed.SeedAvailableAsync(driverOptions, driverId, driverVersion);

        // Dedicated Matching database in the same throwaway container:
        // Matching-owned schema, Matching-owned context. No Driver
        // credentials, no Driver DbContext touch this database.
        var matchingDbName = "matching_harness" + Guid.NewGuid().ToString("N")[..12];
        await using (var admin = new NpgsqlConnection(_pg.ConnectionString))
        {
            await admin.OpenAsync();
            await using var cmd = new NpgsqlCommand($"CREATE DATABASE \"{matchingDbName}\"", admin);
            await cmd.ExecuteNonQueryAsync();
        }

        var matchingCs = new NpgsqlConnectionStringBuilder(_pg.ConnectionString)
        {
            Database = matchingDbName,
        }.ConnectionString;
        var matchingOptions = new DbContextOptionsBuilder<MatchingPersist.MatchingDbContext>()
            .UseNpgsql(matchingCs)
            .Options;
        await using (var mdb = new MatchingPersist.MatchingDbContext(matchingOptions))
            await mdb.Database.MigrateAsync();

        var tripId = Guid.NewGuid();
        var discovery = new HarnessDiscoverySource(new MatchingInfra.DiscoveryOutcome.Discovered(
            Candidates: new[]
            {
                new MatchingDomain.RawCandidate(
                    driverId,
                    DistanceMeters: 100,
                    DerivedStatus: "AVAILABLE",
                    ObservedDriverVersion: driverVersion,
                    LocationCapturedAtUtc: evaluatedAt.UtcDateTime.AddSeconds(-10),
                    Capability: null),
            },
            CorruptExcluded: 0,
            QueryDuration: TimeSpan.FromMilliseconds(3)));
        var matching = new MatchingApplication.MatchingRoundService(
            matchingOptions, discovery, MatchingDomain.MatchingPolicy.Default, new FrozenClock(evaluatedAt));

        var round = await matching.GetOrCreateAsync(tripId, 0, 10.7620, 106.6820);
        var canonical = Assert.IsType<MatchingApplication.MatchingRoundOutcome.CanonicalRound>(round);
        var attempt = Assert.Single(canonical.Attempts);

        // Verbatim ledger values — the ONLY bridge between the services.
        Assert.Equal(driverId, attempt.DriverId);
        Assert.Equal(driverVersion, attempt.ObservedDriverVersion);
        Assert.NotEqual(Guid.Empty, attempt.ReservationId);
        Assert.Equal(tripId, canonical.TripId);

        // Feed the Driver primitive verbatim: no remapping, no new identity.
        var reserve = new ReserveDriverService(
            driverOptions, new FrozenClock(evaluatedAt), new DeferredDriverReservationProjection());
        var first = await reserve.ReserveAsync(new ReserveDriverRequest(
            attempt.DriverId, canonical.TripId, attempt.ReservationId, attempt.ObservedDriverVersion));
        var reserved = Assert.IsType<ReserveDriverOutcome.Reserved>(first);
        Assert.Equal(driverVersion + 1, reserved.Version);

        // Retry of the SAME logical attempt reuses the SAME reservationId
        // and converges to replay — never a second mutation.
        var second = await reserve.ReserveAsync(new ReserveDriverRequest(
            attempt.DriverId, canonical.TripId, attempt.ReservationId, attempt.ObservedDriverVersion));
        var replay = Assert.IsType<ReserveDriverOutcome.ReplaySuccess>(second);
        Assert.Equal(driverVersion + 1, replay.Version);

        // Matching state frozen: still PROCESSING/READY, same identities.
        await using (var mdb = new MatchingPersist.MatchingDbContext(matchingOptions))
        {
            var rounds = await mdb.MatchingRounds.AsNoTracking().ToListAsync();
            var attempts = await mdb.MatchingAttempts.AsNoTracking().ToListAsync();
            var persistedRound = Assert.Single(rounds);
            Assert.Equal(MatchingPersist.MatchingRoundStatuses.Processing, persistedRound.Status);
            var persistedAttempt = Assert.Single(attempts);
            Assert.Equal(MatchingPersist.MatchingAttemptStatuses.Ready, persistedAttempt.Status);
            Assert.Equal(attempt.ReservationId, persistedAttempt.ReservationId);
            Assert.Equal(attempt.DriverId, persistedAttempt.DriverId);
        }

        var driverRow = await DriverSeed.LoadAsync(driverOptions, driverId);
        Assert.NotNull(driverRow);
        Assert.Equal(DriverRowStatuses.Reserved, driverRow.Status);
        Assert.Equal(attempt.ReservationId, driverRow.ReservationId);
        Assert.Equal(tripId, driverRow.ReservedTripId);
    }
}

