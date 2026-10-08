using Matching.Application;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Matching.Tests;

// Deterministic SQLSTATE taxonomy proofs (REPAIR-01, FINDING-01): real Npgsql
// PostgresException objects classified by stable SqlState only — never by
// message text, never by IsTransient alone. No containers, no I/O.
public sealed class MatchingDbTaxonomyTests
{
    private static PostgresException Pg(string sqlState) =>
        new("synthetic test error", "FATAL", "FATAL", sqlState);

    private static PostgresException PgConflict(string sqlState, string constraint) =>
        new("synthetic test error", "FATAL", "FATAL", sqlState,
            null, null, 0, 0, null, null, null, null, null, null, constraint, null, null, null);

    public static TheoryData<string> DependencySqlStates => new()
    {
        PostgresErrorCodes.ConnectionException, // 08000 DBT1
        PostgresErrorCodes.SqlClientUnableToEstablishSqlConnection, // 08001 DBT2
        PostgresErrorCodes.ConnectionDoesNotExist, // 08003 DBT3
        PostgresErrorCodes.SqlServerRejectedEstablishmentOfSqlConnection, // 08004 DBT4
        PostgresErrorCodes.ConnectionFailure, // 08006 DBT5
        PostgresErrorCodes.TransactionResolutionUnknown, // 08007 DBT6
        PostgresErrorCodes.AdminShutdown, // 57P01 DBT7
        PostgresErrorCodes.CrashShutdown, // 57P02 DBT8
        PostgresErrorCodes.CannotConnectNow, // 57P03 DBT9
    };

    [Theory]
    [MemberData(nameof(DependencySqlStates))]
    public void DBT_ConnectionAndShutdownStates_AreDependencyUnavailable(string sqlState)
    {
        Assert.True(MatchingRoundService.IsConnectionFailure(Pg(sqlState)));
        Assert.True(MatchingRoundService.IsConnectionFailure(
            new DbUpdateException("save failed", Pg(sqlState))));
    }

    [Fact]
    public void DBT_ServerSideTimeoutWithoutCallerCancel_IsDependencyUnavailable()
    {
        // 57014 from statement_timeout/server cancellation with a live caller
        // token degrades; caller cancellation keeps its own semantics below.
        Assert.True(MatchingRoundService.IsConnectionFailure(Pg(PostgresErrorCodes.QueryCanceled)));
        Assert.False(MatchingRoundService.IsCallerCanceledQuery(Pg(PostgresErrorCodes.QueryCanceled), default));
    }

    [Fact]
    public void DBT_QueryCanceledWithCallerCanceled_StaysCallerCancellation()
    {
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        var pg = Pg(PostgresErrorCodes.QueryCanceled);
        Assert.False(MatchingRoundService.IsConnectionFailure(pg, cts.Token));
        Assert.True(MatchingRoundService.IsCallerCanceledQuery(pg, cts.Token));
        Assert.False(MatchingRoundService.IsCallerCanceledQuery(pg, default));
    }

    public static TheoryData<string> LoudSqlStates => new()
    {
        PostgresErrorCodes.UniqueViolation, // 23505 DBT10 (reservation/attempt-PK shape; round shape converges, never dependency)
        PostgresErrorCodes.UndefinedTable, // 42P01 DBT11
        PostgresErrorCodes.NotNullViolation, // 23502 DBT12
        PostgresErrorCodes.ForeignKeyViolation, // 23503 DBT13
        PostgresErrorCodes.CheckViolation, // 23514 DBT14
        PostgresErrorCodes.StringDataRightTruncation, // 22001 DBT15
        PostgresErrorCodes.ProtocolViolation, // 08P01: deliberately NOT an ordinary outage
        PostgresErrorCodes.DeadlockDetected, // 40P01: transient-marked but never this business outcome
    };

    [Theory]
    [MemberData(nameof(LoudSqlStates))]
    public void DBT_BugClassStates_StayLoud(string sqlState)
    {
        Assert.False(MatchingRoundService.IsConnectionFailure(Pg(sqlState)));
        Assert.False(MatchingRoundService.IsConnectionFailure(
            new DbUpdateException("save failed", Pg(sqlState))));
        Assert.False(MatchingRoundService.IsConnectionFailure(
            new InvalidOperationException("execution strategy", Pg(sqlState))));
    }

    [Fact]
    public void DBT_RoundIdentityConflict_IsConvergenceNotDependency()
    {
        // 23505 on the round PK converges via winner reload and must never be
        // classified as a generic dependency failure, even though it is a
        // PostgresException.
        var ex = new DbUpdateException("round conflict",
            PgConflict(PostgresErrorCodes.UniqueViolation,
                Matching.Infrastructure.Persistence.MatchingDbContext.RoundPkName));
        Assert.True(MatchingRoundService.IsRoundIdentityConflict(ex));
        Assert.False(MatchingRoundService.IsConnectionFailure(ex));
    }

    [Fact]
    public void DBT_ReservationConflict_IsLoudNotConvergenceNotDependency()
    {
        var ex = new DbUpdateException("reservation conflict",
            PgConflict(PostgresErrorCodes.UniqueViolation,
                Matching.Infrastructure.Persistence.MatchingDbContext.ReservationUniqueName));
        Assert.False(MatchingRoundService.IsRoundIdentityConflict(ex));
        Assert.False(MatchingRoundService.IsConnectionFailure(ex));
    }

    [Fact]
    public void DBT_ExactTimeoutException_IsDependency_DerivedTimeoutIsNot()
    {
        Assert.True(MatchingRoundService.IsConnectionFailure(new TimeoutException("timed out")));
        Assert.False(MatchingRoundService.IsConnectionFailure(new DerivedTimeoutException()));
    }

    [Fact]
    public void DBT_BareProgrammingError_IsNotDependency()
    {
        Assert.False(MatchingRoundService.IsConnectionFailure(new InvalidOperationException("bug")));
        Assert.False(MatchingRoundService.IsConnectionFailure(new ArgumentException("bug")));
    }

    private sealed class DerivedTimeoutException : TimeoutException;
}
