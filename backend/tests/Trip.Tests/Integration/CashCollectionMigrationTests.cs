using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Infrastructure;
using Microsoft.EntityFrameworkCore.Migrations;
using Npgsql;
using Trip.Application;
using Trip.Domain;
using Trip.Domain.Membership;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

[Collection(TripDatabaseCollection.Name)]
public sealed class CashCollectionMigrationTests(TripPostgresFixture fixture)
{
    [Fact]
    public async Task Upgrade_PreservesCompletedLegacyCashWithoutInventingCollection()
    {
        var database = "cash_upgrade_" + Guid.NewGuid().ToString("N");
        await using var admin = new NpgsqlConnection(fixture.ConnectionString);
        await admin.OpenAsync();
        await using (var create = new NpgsqlCommand($"CREATE DATABASE \"{database}\"", admin))
            await create.ExecuteNonQueryAsync();

        var connection = new NpgsqlConnectionStringBuilder(fixture.ConnectionString)
            { Database = database, Pooling = false }.ConnectionString;
        var options = new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(connection).Options;
        var now = new DateTime(2026, 12, 1, 0, 0, 0, DateTimeKind.Utc);
        var created = now.AddHours(-1);
        const string rider = "cash-upgrade-rider";
        const string driver = "cash-upgrade-driver";
        var reservationId = Guid.NewGuid();
        var trip = global::Trip.Domain.Trip.Create(
            Guid.NewGuid(), rider, PricingTestData.Pickup, PricingTestData.Dropoff,
            new FareSnapshot(185000, "VND", "p0-v1", created),
            created, TripServiceTier.Motorbike, TripPaymentMethod.Cash);
        Assert.True(trip.RecordDriverReservation(driver, reservationId, 0, created.AddMinutes(1)));
        Assert.True(trip.RecordDriverAccepted(driver, reservationId, 0, created.AddMinutes(2)));
        Assert.True(trip.MarkPaymentAuthorized(driver, reservationId, 0, "historical-auth", created.AddMinutes(3)));
        Assert.True(trip.StartTrip(driver, reservationId, 0, created.AddMinutes(4)));
        Assert.True(trip.CompleteTrip(driver, reservationId, 0, created.AddMinutes(5)));

        try
        {
            await using (var previous = new TripDbContext(options))
            {
                await previous.GetService<IMigrator>().MigrateAsync("20261127150000_AddTripChatReceipts");
                // Insert the historical row using only columns available at this migration.
                // The current EF model also writes fields added after the upgrade.
                await previous.Database.ExecuteSqlInterpolatedAsync($"""
                    INSERT INTO trips (
                        trip_id, rider_id, state, matching_round, version, created_at, updated_at,
                        pickup_latitude, pickup_longitude, dropoff_latitude, dropoff_longitude,
                        fare_amount_minor, fare_currency, fare_price_version, fare_frozen_at,
                        service_tier, payment_method, assigned_driver_id, reservation_id,
                        is_payment_authorized, payment_operation_key, completed_at,
                        "MatchingProgressVersion", rescue_count)
                    VALUES (
                        {trip.TripId}, {rider}, 'COMPLETED', 0, {trip.Version}, {created}, {trip.UpdatedAt},
                        {trip.Pickup.Latitude}, {trip.Pickup.Longitude}, {trip.Dropoff.Latitude}, {trip.Dropoff.Longitude},
                        185000, 'VND', 'p0-v1', {created},
                        'MOTORBIKE', 'CASH', {driver}, {reservationId},
                        TRUE, 'historical-auth', {trip.CompletedAt}, 0, 0)
                    """);
            }

            await using var upgraded = new TripDbContext(options);
            await upgraded.Database.MigrateAsync();

            Assert.Contains("20261201094352_AddCashCollection", await upgraded.Database.GetAppliedMigrationsAsync());
            Assert.Empty(await upgraded.CashCollections.ToListAsync());
            var historical = await new TripRepository(upgraded).GetAsync(trip.TripId);
            Assert.NotNull(historical);
            Assert.Equal(TripState.Completed, historical.State);
            Assert.Equal(trip.Version, historical.Version);
            Assert.Equal(trip.CompletedAt, historical.CompletedAt);
            Assert.Equal(reservationId, historical.ReservationId);
            Assert.Equal(driver, historical.AssignedDriverId);
            Assert.True(historical.IsPaymentAuthorized);
            Assert.Equal(trip.Fare, historical.Fare);
            Assert.False(historical.Fare.HasBreakdown);
            var membership = await new MembershipService(upgraded, new MembershipOptions()).GetAsync(rider, now);
            Assert.Equal(0, membership.Stats.CompletedTrips);
            Assert.Equal(0, membership.Stats.SpendMinor);
        }
        finally
        {
            await using var drop = new NpgsqlCommand($"DROP DATABASE \"{database}\" WITH (FORCE)", admin);
            await drop.ExecuteNonQueryAsync();
        }
    }
}
