using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using Npgsql;
using Testcontainers.PostgreSql;
using Trip.Infrastructure.Execution;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// Dedicated PostgreSQL container for the cancellation-cleanup executor suite
// . One container per run: executor tests write executor
// state to trip_cleanup_intents and need the full migrated Trip schema
// (trips rows back the FK and carry the void fare snapshot). Tests use
// disjoint deterministic keys, and xUnit serializes collection members.
[CollectionDefinition(Name)]
public sealed class TripCleanupCollection : ICollectionFixture<TripCleanupFixture>
{
    public const string Name = "trip-cleanup";
}

public sealed class TripCleanupFixture : IAsyncLifetime
{
    // Tracks the project's PostgreSQL major line (compose postgres:18.6);
    // never `latest`. Credentials are ephemeral test-only values for the
    // throwaway container, not real secrets.
    private readonly PostgreSqlContainer _container = new PostgreSqlBuilder("postgres:18.6")
        .WithDatabase("trip_cleanup_db")
        .WithUsername("cleanup_app")
        .WithPassword("cleanup-test-only")
        .Build();

    public NpgsqlDataSource DataSource { get; private set; } = null!;

    public string TripDatabaseConnectionString => ConnectionString;

    public async Task InitializeAsync()
    {
        await _container.StartAsync();
        DataSource = NpgsqlDataSource.Create(ConnectionString);

        // Real production migration chain: the executor state columns land
        // through migrations, never through a test-only EnsureCreated.
        await using var db = new TripDbContext(DbContextOptions());
        await db.Database.MigrateAsync();
    }

    public string ConnectionString => _container.GetConnectionString();

    public DbContextOptions<TripDbContext> DbContextOptions() =>
        new DbContextOptionsBuilder<TripDbContext>().UseNpgsql(ConnectionString).Options;

    public Task DisposeAsync()
    {
        DataSource.Dispose();
        return _container.DisposeAsync().AsTask();
    }

    /// <summary>
    /// Seeds a terminal CANCELLED trip row with a fare snapshot. Terminal
    /// state keeps the one-active-Rider index uncontended across tests.
    /// </summary>
    public async Task SeedCancelledTripRowAsync(
        Guid tripId, string riderId, long fareAmountMinor, string fareCurrency)
    {
        await SQL(
            """
                INSERT INTO trips (
                    trip_id, rider_id, state, matching_round, version,
                    created_at, updated_at, fare_amount_minor, fare_currency)
                VALUES (@id, @riderId, 'CANCELLED', 0, 1, @now, @now, @fare, @currency)
                """,
            ("id", tripId), ("riderId", riderId),
            ("now", DateTime.UtcNow), ("fare", fareAmountMinor), ("currency", fareCurrency));
    }

    /// <summary>
    /// Seeds a terminal CANCELLED trip row without any fare snapshot; the
    /// void authority invocation must fail closed, never fabricate a fare.
    /// </summary>
    public async Task SeedCancelledTripRowWithoutFareAsync(Guid tripId, string riderId)
    {
        await SQL(
            """
                INSERT INTO trips (
                    trip_id, rider_id, state, matching_round, version, created_at, updated_at)
                VALUES (@id, @riderId, 'CANCELLED', 0, 1, @now, @now)
                """,
            ("id", tripId), ("riderId", riderId), ("now", DateTime.UtcNow));
    }

    /// <summary>
    /// Seeds a DRIVER_RESERVED trip row with assignment and payment reference
    /// columns for the real-cancellation E2E and void-fare paths.
    /// </summary>
    public async Task SeedReservedTripRowAsync(
        Guid tripId, string riderId, string driverId, Guid reservationId,
        bool paymentAuthorized, string? paymentOperationKey,
        long fareAmountMinor, string fareCurrency)
    {
        await SQL(
            """
                INSERT INTO trips (
                    trip_id, rider_id, state, matching_round, version,
                    created_at, updated_at, fare_amount_minor, fare_currency,
                    assigned_driver_id, reservation_id, is_payment_authorized, payment_operation_key)
                VALUES (@id, @riderId, 'DRIVER_RESERVED', 0, 1, @now, @now,
                        @fare, @currency, @driverId, @reservationId, @authorized, @paymentKey)
                """,
            ("id", tripId), ("riderId", riderId), ("now", DateTime.UtcNow),
            ("fare", fareAmountMinor), ("currency", fareCurrency),
            ("driverId", driverId), ("reservationId", reservationId),
            ("authorized", paymentAuthorized), ("paymentKey", paymentOperationKey));
    }

    /// <summary>Durable commuter-style obligation insert (default Pending).</summary>
    public async Task SeedIntentAsync(Guid tripId, string kind, string identity,
        string? driverId = null, int matchingRound = 0)
    {
        await SQL(
            """
                INSERT INTO trip_cleanup_intents
                    ("TripId", "Kind", "Identity", "DriverId", "MatchingRound", "CreatedAt")
                VALUES (@tripId, @kind, @identity, @driverId, @round, now())
                """,
            ("tripId", tripId), ("kind", kind), ("identity", identity),
            ("driverId", driverId ?? (object)DBNull.Value), ("round", matchingRound));
    }

    /// <summary>Snapshots the durable execution state of one obligation.</summary>
    public async Task<TripCleanupRow?> LoadIntentAsync(Guid tripId, string kind, string identity)
    {
        await using var connection = await DataSource.OpenConnectionAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = """
            SELECT "ExecutorState", "AttemptCount", "LastError",
                   "ClaimedBy", "ClaimExpiresUtc", "CompletedUtc"
            FROM trip_cleanup_intents
            WHERE "TripId" = @tripId AND "Kind" = @kind AND "Identity" = @identity
            """;
        command.Parameters.AddWithValue("tripId", tripId);
        command.Parameters.AddWithValue("kind", kind);
        command.Parameters.AddWithValue("identity", identity);
        await using var reader = await command.ExecuteReaderAsync();
        if (!await reader.ReadAsync()) return null;
        return new TripCleanupRow(
            reader.GetInt32(0),
            reader.GetInt32(1),
            reader.IsDBNull(2) ? null : reader.GetString(2),
            reader.IsDBNull(3) ? null : reader.GetString(3),
            reader.IsDBNull(4) ? null : reader.GetDateTime(4),
            reader.IsDBNull(5) ? null : reader.GetDateTime(5));
    }

    /// <summary>
    /// The production worker with scripted authority transports, one
    /// deterministic claim batch, and per-test timing knobs.
    /// </summary>
    public TripCleanupExecutor NewExecutor(
        IDriverReleaseAuthority? driverAuthority = null,
        IPaymentVoidAuthority? paymentAuthority = null,
        int leaseSeconds = 1,
        int maxAttempts = 6,
        int claimBatchSize = 10,
        int pollIntervalSeconds = 30,
        int retryDelaySeconds = 0)
    {
        var services = new ServiceCollection();
        if (driverAuthority is not null) services.AddSingleton(driverAuthority);
        if (paymentAuthority is not null) services.AddSingleton(paymentAuthority);
        return new(
            DataSource,
            services.BuildServiceProvider(),
            Options.Create(new TripCleanupExecutorOptions
            {
                Enabled = true,
                PollIntervalSeconds = pollIntervalSeconds,
                LeaseSeconds = leaseSeconds,
                ClaimBatchSize = claimBatchSize,
                MaxAttempts = maxAttempts,
                RetryDelaySeconds = retryDelaySeconds,
            }),
            NullLogger<TripCleanupExecutor>.Instance);
    }

    /// <summary>
    /// Wipes cleanup rows for a deterministic next test: executor semantics
    /// are cross-test invariants only when rows from one test can never be
    /// claimed inside another test's drain cycle.
    /// </summary>
    public async Task WipeCleanupDataAsync()
    {
        await using var connection = await DataSource.OpenConnectionAsync();
        await using var intents = connection.CreateCommand();
        intents.CommandText = """DELETE FROM trip_cleanup_intents;""";
        await intents.ExecuteNonQueryAsync();
        await using var trips = connection.CreateCommand();
        trips.CommandText = """DELETE FROM trips;""";
        await trips.ExecuteNonQueryAsync();
        await using var keys = connection.CreateCommand();
        keys.CommandText = """DELETE FROM ride_create_keys;""";
        await keys.ExecuteNonQueryAsync();
    }

    private async Task SQL(string statement, params (string Name, object? Value)[] parameters)
    {
        await using var connection = await DataSource.OpenConnectionAsync();
        await using var command = connection.CreateCommand();
        command.CommandText = statement;
        foreach (var (name, value) in parameters)
        {
            command.Parameters.AddWithValue(name, value ?? DBNull.Value);
        }
        await command.ExecuteNonQueryAsync();
    }
}

/// <summary>Durable execution-state snapshot of one obligation.</summary>
public sealed record TripCleanupRow(
    int ExecutorState,
    int AttemptCount,
    string? LastError,
    string? ClaimedBy,
    DateTime? ClaimExpiresUtc,
    DateTime? CompletedUtc);
