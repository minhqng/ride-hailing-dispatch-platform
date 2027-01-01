using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class TripAssignmentMigrationTests(TripPostgresFixture fixture)
{
    [Fact]
    public async Task UpgradeExistingRow_PreservesAuthority_AndAllowsGuardedAssignment()
    {
        // Generated identifier only; the isolated database never contains user data.
        var name = "assignment_mig_" + Guid.NewGuid().ToString("N");
        await using var admin = new NpgsqlConnection(fixture.ConnectionString);
        await admin.OpenAsync();
        await using (var create = new NpgsqlCommand($"CREATE DATABASE \"{name}\"", admin))
            await create.ExecuteNonQueryAsync();
        var connection = new NpgsqlConnectionStringBuilder(fixture.ConnectionString)
            { Database = name, Pooling = false }.ConnectionString;
        try
        {
            var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(connection).Options;
            await using var db = new TripDbContext(options);
            await db.GetService<IMigrator>().MigrateAsync("20260930143839_AddCreateRideSafety");
            var tripId = Guid.NewGuid();
            var now = new DateTime(2026, 10, 15, 0, 0, 0, DateTimeKind.Utc);
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO trips (trip_id, rider_id, state, matching_round, version,
                  created_at, updated_at, pickup_latitude, pickup_longitude,
                  dropoff_latitude, dropoff_longitude, fare_amount_minor,
                  fare_currency, fare_price_version, fare_frozen_at)
                VALUES ({tripId}, 'migration-rider', 'MATCHING', 0, 1,
                  {now}, {now}, 10.772, 106.698, 10.818, 106.652, 185000, 'VND', 'v1', {now})
                """);
            await db.Database.MigrateAsync();
            var repo = new TripRepository(db);
            var trip = (await repo.GetAsync(tripId))!;
            Assert.Equal(TripState.Matching, trip.State);
            Assert.Equal(1, trip.Version);
            Assert.Equal(now, trip.CreatedAt);
            Assert.Equal(185000, trip.Fare.AmountMinor);
            Assert.Null(trip.AssignedDriverId);
            Assert.Null(trip.ReservationId);
            Assert.False(trip.IsPaymentAuthorized);
            var reservationId = Guid.NewGuid();
            var result = await new Trip.Application.RecordDriverReservationHandler(options)
                .HandleAsync(new(tripId, "driver-migration", reservationId, 0, 1), now);
            Assert.Equal(Trip.Application.RecordDriverReservationStatus.Applied, result.Status);
            var final = (await new CommittedRideReader(options).GetTripAsync(tripId))!;
            Assert.Equal(reservationId, final.ReservationId);
            Assert.Equal(2, final.Version);
            Assert.Equal(185000, final.Fare.AmountMinor);
        }
        finally
        {
            await using var drop = new NpgsqlCommand($"DROP DATABASE \"{name}\" WITH (FORCE)", admin);
            await drop.ExecuteNonQueryAsync();
        }
    }
}
