using Notification;

namespace Notification.Tests;

public sealed class NotificationStoreTests
{
    [Fact]
    public void Repeated_notification_identity_is_confined_to_delivery_records()
    {
        var store = new NotificationStore();
        var now = DateTimeOffset.UtcNow;

        var first = store.RecordAttempt("msg-1", "trip-1", "TRIP_UPDATED", now);
        var duplicate = store.RecordAttempt("msg-1", "trip-1", "TRIP_UPDATED", now.AddSeconds(1));

        Assert.Equal(1, first.AttemptCount);
        Assert.Equal(2, duplicate.AttemptCount);
        Assert.Single(store.Snapshot());
        var stale = store.RecordAttempt("msg-1", "trip-1", "TRIP_UPDATED", now.AddMinutes(-1));
        Assert.Equal(duplicate.UpdatedAt, stale.UpdatedAt);
        Assert.Equal(3, stale.AttemptCount);
    }

    [Fact]
    public async Task Notification_repository_writes_only_its_owned_delivery_table()
    {
        await using var postgres = new Testcontainers.PostgreSql.PostgreSqlBuilder("postgres:18.6")
            .WithDatabase("notification_db")
            .WithUsername("postgres")
            .WithPassword("notification-test")
            .Build();
        await postgres.StartAsync();
        await using (var admin = new Npgsql.NpgsqlConnection(postgres.GetConnectionString()))
        {
            await admin.OpenAsync();
            foreach (var sql in new[] {
                "CREATE ROLE notification_app LOGIN PASSWORD 'notification-test'",
                "ALTER DATABASE notification_db OWNER TO notification_app",
                "CREATE DATABASE trip_db",
                "CREATE DATABASE payment_db",
                "CREATE DATABASE driver_db",
                "REVOKE CONNECT ON DATABASE driver_db FROM PUBLIC",
                "REVOKE CONNECT ON DATABASE trip_db FROM PUBLIC",
                "REVOKE CONNECT ON DATABASE payment_db FROM PUBLIC"
            })
            {
                await using var command = new Npgsql.NpgsqlCommand(sql, admin);
                await command.ExecuteNonQueryAsync();
            }
        }
        foreach (var database in new[] { "trip_db", "payment_db", "driver_db" })
        {
            var adminSettings = new Npgsql.NpgsqlConnectionStringBuilder(postgres.GetConnectionString()) { Database = database };
            await using var admin = new Npgsql.NpgsqlConnection(adminSettings.ConnectionString);
            await admin.OpenAsync();
            await using var create = new Npgsql.NpgsqlCommand("CREATE TABLE business_state (id int PRIMARY KEY, status text); INSERT INTO business_state VALUES (1, 'unchanged')", admin);
            await create.ExecuteNonQueryAsync();
        }
        var settings = new Npgsql.NpgsqlConnectionStringBuilder(postgres.GetConnectionString()) { Username = "notification_app" };
        await using var dataSource = Npgsql.NpgsqlDataSource.Create(settings.ConnectionString);
        var schema = await File.ReadAllTextAsync(Path.Combine(AppContext.BaseDirectory, "notification-schema.sql"));
        await using (var connection = await dataSource.OpenConnectionAsync())
        await using (var command = new Npgsql.NpgsqlCommand(schema, connection))
            await command.ExecuteNonQueryAsync();

        var repository = new NotificationRepository(dataSource);
        var first = await repository.RecordAttemptAsync("event-1", "trip-1", "TRIP_UPDATED",
            DateTimeOffset.UtcNow, CancellationToken.None);
        var second = await repository.RecordAttemptAsync("event-1", "trip-1", "TRIP_UPDATED",
            DateTimeOffset.UtcNow.AddSeconds(1), CancellationToken.None);

        Assert.Equal(1, first.AttemptCount);
        Assert.Equal(2, second.AttemptCount);
        var stale = await repository.RecordAttemptAsync("event-1", "trip-1", "TRIP_UPDATED",
            DateTimeOffset.UtcNow.AddDays(-1), CancellationToken.None);
        Assert.Equal(second.UpdatedAt, stale.UpdatedAt);
        Assert.Equal(3, stale.AttemptCount);
        await using var verify = await dataSource.OpenConnectionAsync();
        var tables = (await Dapper.SqlMapper.QueryAsync<string>(verify,
            "SELECT table_name FROM information_schema.tables WHERE table_schema='public' AND table_type='BASE TABLE'")).ToArray();
        Assert.Equal(new[] { "device_registrations", "notification_deliveries", "notification_inbox", "notification_jobs" }, tables.Order().ToArray());
        await Assert.ThrowsAsync<InvalidOperationException>(() => repository.RecordAttemptAsync(
            "event-1", "other-trip", "TRIP_UPDATED", DateTimeOffset.UtcNow, CancellationToken.None));
        var pipeline = new NotificationPipeline(dataSource);
        await pipeline.RegisterAsync("rider", Guid.NewGuid(), "fixture-device", default);
        var id = Guid.NewGuid(); var resource = Guid.NewGuid().ToString("D");
        await pipeline.EnqueueAsync(new RideHailing.Messaging.MessageEnvelopeV1<NotificationSignal>(id,
            "NotificationRequested", 1, DateTimeOffset.UtcNow, "independence", null, resource, 1,
            new(id, "rider", "Trip", resource, "TripChanged")), default);
        await pipeline.DeliverOneAsync(new FailingSender(), default);
        foreach (var database in new[] { "trip_db", "payment_db", "driver_db" })
        {
            var deniedSettings = new Npgsql.NpgsqlConnectionStringBuilder(settings.ConnectionString) { Database = database };
            await using var denied = new Npgsql.NpgsqlConnection(deniedSettings.ConnectionString);
            var error = await Assert.ThrowsAsync<Npgsql.PostgresException>(() => denied.OpenAsync());
            Assert.Equal("42501", error.SqlState);
            var adminSettings = new Npgsql.NpgsqlConnectionStringBuilder(postgres.GetConnectionString()) { Database = database };
            await using var admin = new Npgsql.NpgsqlConnection(adminSettings.ConnectionString);
            await admin.OpenAsync();
            Assert.Equal("unchanged", await Dapper.SqlMapper.ExecuteScalarAsync<string>(admin, "SELECT status FROM business_state WHERE id=1"));
        }
    }
    private sealed class FailingSender : INotificationSender {
        public Task<SendOutcome> SendAsync(string token, NotificationSignal signal, CancellationToken ct)
            => Task.FromResult(SendOutcome.Retryable);
    }
}
