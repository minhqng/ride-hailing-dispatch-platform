using System.Data;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Integration;

// Test-only fault injectors for the membership persistence boundary. Both are
// disarmed by default and carry a mutable target, so a host can be built once
// and an individual test can arm exactly one deterministic fault.

// Forces the lost race on the rider_memberships primary key: immediately before
// EF executes its own INSERT of the rider's membership row, this plants the
// competing row through a SEPARATE committed connection. The context's ambient
// transaction then receives a genuine 23505 from PostgreSQL, not a simulated
// exception, and the interceptor records the ACTUAL SQLSTATE observed.
public sealed class PlantRivalMembershipInterceptor : SaveChangesInterceptor
{
    private int plantCount;

    public string? ConnectionString { get; set; }

    public string? RiderId { get; set; }

    public string Tier { get; set; } = "SILVER";

    public DateTime RivalUpdatedAt { get; set; } = DateTime.UtcNow.AddMinutes(-7);

    public int PlantCount => plantCount;

    public Exception? ObservedFailure { get; private set; }

    public string? ObservedSqlState { get; private set; }

    public void Arm(string connectionString, string riderId, string tier, DateTime rivalUpdatedAt)
    {
        ConnectionString = connectionString;
        RiderId = riderId;
        Tier = tier;
        RivalUpdatedAt = rivalUpdatedAt;
        plantCount = 0;
        ObservedFailure = null;
        ObservedSqlState = null;
    }

    public override async ValueTask<InterceptionResult<int>> SavingChangesAsync(
        DbContextEventData eventData, InterceptionResult<int> result,
        CancellationToken cancellationToken = default)
    {
        var insertingMembership = eventData.Context?.ChangeTracker
            .Entries<RiderMembership>().Any(e => e.State == EntityState.Added) == true;
        if (insertingMembership && RiderId is { } rider && ConnectionString is { } connectionString &&
            Interlocked.Exchange(ref plantCount, 1) == 0)
        {
            await using var rival = new NpgsqlConnection(connectionString);
            await rival.OpenAsync(cancellationToken);
            await using var insert = new NpgsqlCommand(
                "INSERT INTO rider_memberships " +
                "(\"RiderId\", \"Tier\", \"IsOverride\", \"OverrideReason\", \"CreatedAt\", \"UpdatedAt\") " +
                "VALUES (@rider, @tier, false, NULL, @at, @at)", rival);
            insert.Parameters.AddWithValue("rider", rider);
            insert.Parameters.AddWithValue("tier", Tier);
            insert.Parameters.AddWithValue("at", RivalUpdatedAt);
            await insert.ExecuteNonQueryAsync(cancellationToken);
        }

        return result;
    }

    public override Task SaveChangesFailedAsync(
        DbContextErrorEventData eventData, CancellationToken cancellationToken = default)
    {
        ObservedFailure ??= eventData.Exception;
        (ObservedSqlState, _) = Describe(eventData.Exception);
        return Task.CompletedTask;
    }

    public static (string? SqlState, string Type) Describe(Exception? exception)
    {
        for (var cursor = exception; cursor is not null; cursor = cursor.InnerException)
        {
            if (cursor is PostgresException postgres) return (postgres.SqlState, cursor.GetType().Name);
        }

        return (null, exception?.GetType().Name ?? "none");
    }
}

// Forces a membership persistence failure that PostgreSQL-level recovery cannot
// absorb, so the enclosing unit of work must roll back. The exception is an
// NpgsqlException, the same family a real transport/store failure surfaces as, so
// the endpoint's documented indeterminate-outcome branch is exercised rather than
// a synthetic status code.
public sealed class FailMembershipSaveInterceptor : SaveChangesInterceptor
{
    public int RemainingFailures { get; set; }

    public string Reason { get; set; } = "injected membership persistence failure";

    public override ValueTask<InterceptionResult<int>> SavingChangesAsync(
        DbContextEventData eventData, InterceptionResult<int> result,
        CancellationToken cancellationToken = default)
    {
        var insertingMembership = eventData.Context?.ChangeTracker
            .Entries<RiderMembership>().Any(e => e.State == EntityState.Added) == true;
        if (insertingMembership && RemainingFailures > 0)
        {
            RemainingFailures--;
            throw new NpgsqlException(Reason);
        }

        return ValueTask.FromResult(result);
    }
}
