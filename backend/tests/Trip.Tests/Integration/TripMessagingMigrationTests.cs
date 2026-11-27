using System.Data.Common;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using RideHailing.Messaging;
using Trip.Infrastructure.Persistence;
using Trip.Messaging;
using Xunit;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripMessagingMigrationTests(TripPostgresFixture fixture)
{
    private static readonly string[] IncomingMigrations =
    ["20261017134430_AddTripAsyncReceipts", "20261017160817_AddDriverSourceFence"];

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Delivered_cleanup_schema_upgrades_without_losing_data_and_failed_upgrade_rolls_back(bool failFirst)
    {
        // This database is owned exclusively by this test; its identifier is generated here.
        var database = "trip_message_upgrade_" + Guid.NewGuid().ToString("N");
        await using var admin = new NpgsqlConnection(fixture.ConnectionString);
        await admin.OpenAsync();
        await using (var create = new NpgsqlCommand($"CREATE DATABASE \"{database}\"", admin))
            await create.ExecuteNonQueryAsync();
        var connectionString = new NpgsqlConnectionStringBuilder(fixture.ConnectionString) { Database = database }.ConnectionString;
        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(connectionString).Options;
        try
        {
            await using var db = new TripDbContext(options);
            var assembly = db.GetService<IMigrationsAssembly>();
            var generator = db.GetService<IMigrationsSqlGenerator>();
            var history = db.GetService<IHistoryRepository>();
            await db.Database.ExecuteSqlRawAsync(history.GetCreateIfNotExistsScript());
            // Apply the unchanged delivered migrations, including cleanup execution,
            // without the incoming receipt migrations whose timestamps precede it.
            foreach (var entry in assembly.Migrations.Where(x => !IncomingMigrations.Contains(x.Key)).OrderBy(x => x.Key))
            {
                var migration = assembly.CreateMigration(entry.Value, db.Database.ProviderName!);
                foreach (var command in generator.Generate(migration.UpOperations, migration.TargetModel))
                    await db.Database.ExecuteSqlRawAsync(command.CommandText);
                // Hand-written additive migrations may omit a design-time target
                // model; fall back to the provider's current product version so
                // the history row still records a valid version.
                var version = (string?)migration.TargetModel.FindAnnotation("ProductVersion")?.Value
                    ?? (string)db.Model.FindAnnotation("ProductVersion")!.Value!;
                await db.Database.ExecuteSqlRawAsync(history.GetInsertScript(new HistoryRow(entry.Key, version)));
            }
            var beforeHistory = (await db.Database.GetAppliedMigrationsAsync()).ToArray();
            Assert.Contains("20261019141500_AddCleanupExecutorState", beforeHistory);
            Assert.DoesNotContain(beforeHistory, IncomingMigrations.Contains);

            var tripId = Guid.NewGuid();
            var reservationId = Guid.NewGuid();
            var now = new DateTime(2026, 10, 21, 0, 0, 0, DateTimeKind.Utc);
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO trips (trip_id,rider_id,state,matching_round,version,created_at,updated_at,
                    pickup_latitude,pickup_longitude,dropoff_latitude,dropoff_longitude,
                    fare_amount_minor,fare_currency,fare_price_version,fare_frozen_at,
                    assigned_driver_id,reservation_id,is_payment_authorized,
                    fare_distance_meters,fare_duration_seconds,fare_distance_source,fare_route_hash,
                    fare_base_minor,fare_distance_minor,fare_time_minor,fare_booking_minor,
                    fare_toll_minor,fare_parking_minor,fare_waiting_minor,fare_subtotal_minor,
                    fare_min_adjustment_minor,fare_surge_minor,fare_surge_bps,promo_code,
                    fare_promo_discount_minor,fare_tax_minor,fare_tax_mode,fare_commission_minor,
                    fare_driver_net_minor,membership_tier,fare_membership_discount_minor)
                VALUES ({tripId},'upgrade-rider','CANCELLED',3,7,{now},{now},10,106,11,106,
                    10000,'VND','v1',{now},'upgrade-driver',{reservationId},false,
                    0,0,'LEGACY',null,0,0,0,0,0,0,0,0,0,0,0,null,0,0,'INCLUDED',0,0,'BRONZE',0);
                INSERT INTO ride_create_keys (rider_id,idempotency_key,request_fingerprint,trip_id,created_at)
                VALUES ('upgrade-rider','upgrade-key','original-fingerprint',{tripId},{now});
                INSERT INTO trip_cleanup_intents ("TripId","Kind","Identity","DriverId","MatchingRound","CreatedAt",
                    "ExecutorState","AttemptCount","ClaimedBy","ClaimExpiresUtc","LastAttemptUtc","LastError")
                VALUES ({tripId},'ReleaseReservation',{reservationId.ToString("D")},'upgrade-driver',3,{now},
                    1,2,'original-executor',{now.AddMinutes(1)},{now},'original-diagnostic');
                """);
            var before = await CaptureAsync(db);
            if (failFirst)
            {
                var failingOptions = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(connectionString)
                    .AddInterceptors(new FailReceiptHistoryInsert()).Options;
                await using (var failing = new TripDbContext(failingOptions))
                    await Assert.ThrowsAsync<IOException>(() => failing.Database.MigrateAsync());
                await using var observed = new TripDbContext(options);
                Assert.Equal(before, await CaptureAsync(observed));
                Assert.Equal(beforeHistory, (await observed.Database.GetAppliedMigrationsAsync()).ToArray());
                Assert.Null(await observed.Database.SqlQueryRaw<string?>(
                    "SELECT to_regclass('public.trip_message_receipts')::text AS \"Value\"").SingleAsync());
                Assert.Equal(0, await observed.Database.SqlQueryRaw<int>(
                    "SELECT count(*)::int AS \"Value\" FROM information_schema.columns WHERE table_name='trips' AND column_name LIKE 'Matching%'").SingleAsync());
            }

            await db.Database.MigrateAsync();
            Assert.False(db.Database.HasPendingModelChanges());
            Assert.Equal(before, await CaptureAsync(db));
            Assert.True(await db.Database.SqlQueryRaw<bool>(
                "SELECT attnotnull AS \"Value\" FROM pg_attribute WHERE attrelid='trips'::regclass AND attname='MatchingProgressVersion'").SingleAsync());
            var applied = (await db.Database.GetAppliedMigrationsAsync()).ToArray();
            Assert.Equal(beforeHistory.Length + IncomingMigrations.Length, applied.Length);
            Assert.Equal(applied.Length, applied.Distinct().Count());
            Assert.All(beforeHistory.Concat(IncomingMigrations), id => Assert.Contains(id, applied));
            var saved = Assert.Single(await db.Trips.AsNoTracking().ToListAsync());
            Assert.Equal(7, saved.Version);
            Assert.Equal(reservationId, saved.ReservationId);
            Assert.Null(saved.MatchingStage);
            Assert.Equal(0, saved.MatchingProgressVersion);

            var payload = JsonSerializer.SerializeToElement(new TripIntegrationFact(tripId, 3, "upgrade-driver", reservationId));
            var message = new MessageEnvelopeV1<JsonElement>(Guid.NewGuid(), "DriverReserved", 1, now,
                "upgrade-correlation", "upgrade-cause", "upgrade-driver", 9, payload);
            await new TripMessageHandler(options).HandleAsync(message, default);
            await db.Database.MigrateAsync();
            var receipt = Assert.Single(await db.MessageReceipts.AsNoTracking().ToListAsync());
            Assert.Equal(message.MessageId, receipt.MessageId);
            Assert.Equal("upgrade-driver", receipt.SourceAggregateId);
            Assert.Equal(9, receipt.SourceVersion);
            Assert.Equal("CleanupRequired", receipt.Outcome);
            Assert.Equal(before, await CaptureAsync(db));
            Assert.Equal(applied, (await db.Database.GetAppliedMigrationsAsync()).ToArray());
        }
        finally
        {
            await using var drop = new NpgsqlCommand($"DROP DATABASE \"{database}\" WITH (FORCE)", admin);
            await drop.ExecuteNonQueryAsync();
        }
    }

    private static async Task<string[]> CaptureAsync(TripDbContext db)
    {
        var rows = await db.Database.SqlQueryRaw<string>("""
            SELECT 'trip:' || (to_jsonb(t)-ARRAY['MatchingStage','MatchingStatus','MatchingProgressVersion'])::text AS "Value" FROM trips t
            UNION ALL SELECT 'cleanup:' || to_jsonb(c)::text FROM trip_cleanup_intents c
            UNION ALL SELECT 'key:' || to_jsonb(k)::text FROM ride_create_keys k
            UNION ALL SELECT 'constraint:' || jsonb_build_array(conrelid::regclass::text,conname,pg_get_constraintdef(oid))::text
                FROM pg_constraint WHERE conrelid IN ('trips'::regclass,'trip_cleanup_intents'::regclass,'ride_create_keys'::regclass)
                    AND conname <> 'trips_MatchingProgressVersion_not_null'
            UNION ALL SELECT 'index:' || indexdef FROM pg_indexes WHERE schemaname='public'
                AND tablename IN ('trips','trip_cleanup_intents','ride_create_keys')
            """).ToArrayAsync();
        return rows.Order(StringComparer.Ordinal).ToArray();
    }

    private sealed class FailReceiptHistoryInsert : DbCommandInterceptor
    {
        public override ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(DbCommand command,
            CommandEventData eventData, InterceptionResult<int> result, CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("INSERT INTO \"__EFMigrationsHistory\"", StringComparison.Ordinal) &&
                command.CommandText.Contains(IncomingMigrations[0], StringComparison.Ordinal))
                throw new IOException("Injected before receipt migration history commit.");
            return base.NonQueryExecutingAsync(command, eventData, result, cancellationToken);
        }
    }
}
