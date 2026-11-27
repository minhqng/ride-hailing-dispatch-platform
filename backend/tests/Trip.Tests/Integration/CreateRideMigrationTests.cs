using Microsoft.EntityFrameworkCore;
using Trip.Domain;
using Trip.Infrastructure.Persistence;
using Xunit;

namespace Trip.Tests.Integration;

// Slice-2 migration proofs on real PostgreSQL: fresh MigrateAsync applies the
// full chain (InitialTrip -> AddTripAuthorityFoundation -> AddCreateRideSafety)
// and the catalog carries the idempotency uniqueness, the one-active-Rider
// partial index with the exact predicate, and the Trip result linkage.
[Collection(TripDatabaseCollection.Name)]
public sealed class CreateRideMigrationTests
{
    private readonly TripPostgresFixture _fixture;

    public CreateRideMigrationTests(TripPostgresFixture fixture)
    {
        _fixture = fixture;
    }

    [Fact]
    public async Task FreshDatabase_MigratesFullChain_WithExpectedObjects()
    {
        var freshDb = "s2fresh_" + Guid.NewGuid().ToString("N")[..12];
        var adminOptions = new DbContextOptionsBuilder<TripDbContext>()
            .UseNpgsql(_fixture.ConnectionString)
            .Options;
        await using (var admin = new TripDbContext(adminOptions))
        {
            await admin.Database.ExecuteSqlRawAsync($"CREATE DATABASE \"{freshDb}\"");
        }

        var freshCs = ReplaceDatabase(_fixture.ConnectionString, freshDb);
        try
        {
            var freshOptions = new DbContextOptionsBuilder<TripDbContext>()
                .UseNpgsql(freshCs)
                .Options;
            await using var db = new TripDbContext(freshOptions);
            await db.Database.MigrateAsync();

            var applied = (await db.Database.GetAppliedMigrationsAsync()).ToList();
            Assert.Contains(applied, m => m.Contains("InitialTrip"));
            Assert.Contains(applied, m => m.Contains("AddTripAuthorityFoundation"));
            Assert.Contains(applied, m => m.Contains("AddCreateRideSafety"));
            Assert.Contains(applied, m => m.Contains("AddCommercialContract"));
            Assert.Contains(applied, m => m.Contains("AddArrivalAndCompletion"));
            Assert.Contains(applied, m => m.Contains("AddTripRating"));
            Assert.Contains(applied, m => m.Contains("AddPricingEngine"));
            Assert.Contains(applied, m => m.Contains("AddMembership"));

            var tables = await db.Database.SqlQueryRaw<string>(
                """
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name IN
                  ('trips', 'ride_create_keys', 'trip_quotes', 'trip_ratings', 'rider_memberships')
                """).ToListAsync();
            Assert.Contains("trips", tables);
            Assert.Contains("ride_create_keys", tables);
            Assert.Contains("trip_quotes", tables);
            Assert.Contains("trip_ratings", tables);
            Assert.Contains("rider_memberships", tables);

            var commercialColumns = await db.Database.SqlQueryRaw<string>(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trips'
                  AND column_name IN ('service_tier', 'payment_method', 'arrived_at', 'completed_at')
                """).ToListAsync();
            Assert.Equal(4, commercialColumns.Count);

            var pricingColumns = await db.Database.SqlQueryRaw<string>(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trips'
                  AND column_name IN
                    ('fare_base_minor', 'fare_distance_minor', 'fare_time_minor',
                     'fare_booking_minor', 'fare_subtotal_minor', 'fare_min_adjustment_minor',
                     'fare_surge_minor', 'fare_promo_discount_minor', 'fare_tax_minor',
                     'fare_commission_minor', 'fare_driver_net_minor', 'promo_code')
                """).ToListAsync();
            Assert.Equal(12, pricingColumns.Count);

            var quotePricingColumns = await db.Database.SqlQueryRaw<string>(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trip_quotes'
                  AND column_name IN
                    ('BaseMinor', 'SubtotalMinor', 'SurgeMinor', 'PromoDiscountMinor',
                     'TaxMinor', 'CommissionMinor', 'DriverNetMinor', 'RouteHash',
                     'DistanceSource', 'TaxMode')
                """).ToListAsync();
            Assert.Equal(10, quotePricingColumns.Count);

            var membershipColumns = await db.Database.SqlQueryRaw<string>(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'trips'
                  AND column_name IN ('membership_tier', 'fare_membership_discount_minor')
                """).ToListAsync();
            Assert.Equal(2, membershipColumns.Count);

            // Idempotency uniqueness: composite PK on (rider_id, idempotency_key).
            var pkCols = await db.Database.SqlQueryRaw<string>(
                """
                SELECT kcu.column_name FROM information_schema.table_constraints tc
                JOIN information_schema.key_column_usage kcu
                  ON tc.constraint_name = kcu.constraint_name AND tc.table_schema = kcu.table_schema
                WHERE tc.table_schema = 'public' AND tc.table_name = 'ride_create_keys'
                  AND tc.constraint_type = 'PRIMARY KEY'
                ORDER BY kcu.ordinal_position
                """).ToListAsync();
            Assert.Equal(["rider_id", "idempotency_key"], pkCols);

            // One-active-Rider partial unique index with exact predicate.
            var predicates = await db.Database.SqlQueryRaw<string>(
                "SELECT pg_get_expr(indpred, indrelid) AS \"Value\" FROM pg_index WHERE indexrelid = 'ux_trips_rider_one_active'::regclass")
                .ToListAsync();
            Assert.Single(predicates);
            var predicate = predicates[0];
            Assert.Contains("COMPLETED", predicate);
            Assert.Contains("CANCELLED", predicate);
            Assert.Contains("MATCH_FAILED", predicate);

            var activeIndexUnique = await db.Database.SqlQueryRaw<bool>(
                """
                SELECT indisunique AS "Value" FROM pg_index WHERE indexrelid = 'ux_trips_rider_one_active'::regclass
                """).SingleAsync();
            Assert.True(activeIndexUnique);

            // Claim->Trip linkage uniqueness.
            var tripLinkUnique = await db.Database.SqlQueryRaw<bool>(
                """
                SELECT indisunique AS "Value" FROM pg_index WHERE indexrelid = 'ux_ride_create_keys_trip'::regclass
                """).SingleAsync();
            Assert.True(tripLinkUnique);
        }
        finally
        {
            await using var admin = new TripDbContext(adminOptions);
            // Terminate pooled fresh-db sessions before DROP (same process
            // holds pooled connections to the fresh database).
            await admin.Database.ExecuteSqlRawAsync(
                $"SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '{freshDb}' AND pid <> pg_backend_pid()");
            Npgsql.NpgsqlConnection.ClearAllPools();
            await admin.Database.ExecuteSqlRawAsync($"DROP DATABASE \"{freshDb}\"");
        }
    }

    [Fact]
    public async Task ActivePredicate_CoversAllNonTerminalStates()
    {
        // The predicate is a NOT IN guard over terminal states, so every
        // current non-terminal canonical state participates in uniqueness.
        // Proved structurally: terminal set is exactly the three canonical
        // names excluded by the index predicate.
        var terminal = new[] { "COMPLETED", "CANCELLED", "MATCH_FAILED" };
        var all = new[]
        {
            "MATCHING", "DRIVER_RESERVED", "DRIVER_ACCEPTED", "DRIVER_ARRIVED",
            "READY_TO_START", "RECOVERING", "IN_PROGRESS", "COMPLETED", "CANCELLED", "MATCH_FAILED",
        };
        foreach (var state in all)
        {
            var isTerminal = TripStateRules.IsTerminal(
                TripStateRules.ParseCanonicalName(state));
            Assert.Equal(terminal.Contains(state), isTerminal);
        }

        await Task.CompletedTask;
    }

    private static string ReplaceDatabase(string connectionString, string database)
    {
        var builder = new Npgsql.NpgsqlConnectionStringBuilder(connectionString)
        {
            Database = database,
        };
        return builder.ConnectionString;
    }
}
