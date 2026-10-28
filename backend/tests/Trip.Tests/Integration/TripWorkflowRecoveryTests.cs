using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripWorkflowRecoveryTests(TripPostgresFixture fixture)
{
    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Existing_W09_assignment_is_adopted_without_replacing_payment_lineage(bool authorized)
    {
        var schema = "legacy_" + Guid.NewGuid().ToString("N");
        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(
            new NpgsqlConnectionStringBuilder(fixture.ConnectionString) { SearchPath = schema }.ConnectionString).Options;
        await using var db = new TripDbContext(options);
        await db.Database.ExecuteSqlRawAsync($"CREATE SCHEMA {schema}");
        try
        {
            await db.Database.MigrateAsync();
            // Remove only W10 schema/history in an isolated test schema. All
            // delivered W09 migrations, including executor columns, stay applied.
            await db.Database.ExecuteSqlRawAsync("""
                DROP TABLE trip_sagas;
                ALTER TABLE trip_cleanup_intents DROP COLUMN "ConfirmedAt";
                ALTER TABLE trips DROP COLUMN "rescue_count";
                ALTER TABLE trips DROP COLUMN "pickup_context_revoked_at";
                DELETE FROM "__EFMigrationsHistory" WHERE "MigrationId" IN
                    ('20261018120444_AddPersistedTripSaga', '20261025044046_AddRideRescue');
                """);
            // Re-apply the deleted migrations so the current model's columns
            // exist again; the Trip Saga row itself is what stays absent.
            await db.Database.MigrateAsync();
            var now = DateTime.UtcNow;
            var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(),
                new GeoPoint(10, 106), new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", now), now);
            var reservation = Guid.NewGuid();
            trip.RecordDriverReservation("legacy-driver", reservation, 0, now);
            trip.RecordDriverAccepted("legacy-driver", reservation, 0, now);
            if (authorized) trip.MarkPaymentAuthorized("legacy-driver", reservation, 0, "existing-authorize", now);
            await new TripRepository(db).AddAsync(trip);
            var originalIds = await db.Outbox.Select(x => x.MessageId).ToListAsync();
            await db.Database.MigrateAsync();
            var recovery = new TripWorkflowRecovery(options);
            Assert.Equal(1, await recovery.ReconcileAsync());
            Assert.Equal(0, await recovery.ReconcileAsync());
            db.ChangeTracker.Clear();
            var saga = await db.Sagas.SingleAsync();
            Assert.Equal(trip.TripId, saga.TripId);
            Assert.Equal(reservation, saga.ReservationId);
            Assert.Equal(authorized ? "existing-authorize" : TripWorkflow.OperationKey(trip.TripId, "authorize"), saga.AuthorizationKey);
            Assert.Equal(authorized, saga.AuthorizationSucceeded);
            Assert.Equal(authorized ? 0 : 1, await db.Outbox.CountAsync(x => x.MessageType == "AuthorizePayment"));
            var recoveredIds = await db.Outbox.Select(x => x.MessageId).ToListAsync();
            Assert.All(originalIds, id => Assert.Contains(id, recoveredIds));
            Assert.Equal(trip.Version, (await db.Trips.SingleAsync()).Version);
            Assert.True(await db.Database.SqlQueryRaw<int>("""
                SELECT 1 AS "Value" FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = 'trip_cleanup_intents' AND column_name = 'ExecutorState'
                """).AnyAsync());
        }
        finally
        {
            await db.Database.ExecuteSqlRawAsync($"DROP SCHEMA {schema} CASCADE");
        }
    }

    [Fact]
    public async Task Executor_confirmation_resumes_compensation_but_unknown_execution_does_not()
    {
        var schema = "executor_" + Guid.NewGuid().ToString("N");
        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(
            new NpgsqlConnectionStringBuilder(fixture.ConnectionString) { SearchPath = schema }.ConnectionString).Options;
        await using var db = new TripDbContext(options);
        await db.Database.ExecuteSqlRawAsync($"CREATE SCHEMA {schema}");
        try
        {
            await db.Database.MigrateAsync();
            var now = DateTime.UtcNow;
            var trip = Trip.Domain.Trip.Create(Guid.NewGuid(), Guid.NewGuid().ToString(),
                new GeoPoint(10, 106), new GeoPoint(11, 106), new FareSnapshot(10000, "VND", "v1", now), now);
            trip.RecordDriverReservation("executor-driver", Guid.NewGuid(), 0, now);
            trip.RecordDriverAccepted(trip.AssignedDriverId!, trip.ReservationId!.Value, 0, now);
            await new TripRepository(db).AddAsync(trip);
            await new TripRepository(db).SaveAsync(trip);
            var saga = await db.Sagas.SingleAsync(x => x.TripId == trip.TripId);
            saga.AuthorizationResolved = true;
            saga.AuthorizationSucceeded = false;
            saga.CancelRequested = true;
            saga.Move("COMPENSATING", "COMPENSATING", null, now, "AUTH_FAILED");
            var cleanup = new TripCleanupIntent { TripId = trip.TripId, Kind = "ReleaseReservation",
                Identity = trip.ReservationId.Value.ToString("D"), DriverId = trip.AssignedDriverId, MatchingRound = 0,
                CreatedAt = now, ExecutorState = TripCleanupExecutionState.RetryableFailure };
            db.CleanupIntents.Add(cleanup);
            await db.SaveChangesAsync();
            var recovery = new TripWorkflowRecovery(options);
            await recovery.ReconcileAsync();
            Assert.Equal("DRIVER_ACCEPTED", (await db.Trips.AsNoTracking().SingleAsync(x => x.TripId == trip.TripId)).State);
            cleanup.ExecutorState = TripCleanupExecutionState.Completed;
            cleanup.CompletedUtc = now;
            await db.SaveChangesAsync();
            await recovery.ReconcileAsync();
            db.ChangeTracker.Clear();
            Assert.Equal("CANCELLED", (await db.Trips.SingleAsync(x => x.TripId == trip.TripId)).State);
            Assert.Equal("COMPENSATED", (await db.Sagas.SingleAsync(x => x.TripId == trip.TripId)).Status);
            var confirmed = await db.CleanupIntents.SingleAsync(x => x.TripId == trip.TripId);
            Assert.NotNull(confirmed.CompletedUtc);
            Assert.Equal(confirmed.CompletedUtc, confirmed.ConfirmedAt);
            Assert.Equal(0, await recovery.ReconcileAsync());
        }
        finally
        {
            await db.Database.ExecuteSqlRawAsync($"DROP SCHEMA {schema} CASCADE");
        }
    }
}
