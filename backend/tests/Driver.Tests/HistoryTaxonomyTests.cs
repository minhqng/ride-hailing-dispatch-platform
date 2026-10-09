using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

// Deterministic SQLSTATE taxonomy proofs for the W7 classifiers (P19,
// §37): real Npgsql PostgresException objects classified by stable
// SqlState plus narrow constraint name only. No containers, no I/O.
public sealed class HistoryTaxonomyTests
{
    private static PostgresException Pg(string sqlState) =>
        new("synthetic test error", "FATAL", "FATAL", sqlState);

    private static PostgresException PgConflict(string sqlState, string constraint) =>
        new("synthetic test error", "FATAL", "FATAL", sqlState,
            null, null, 0, 0, null, null, null, null, null, null, constraint, null, null, null);

    public static TheoryData<string> DependencySqlStates => new()
    {
        PostgresErrorCodes.ConnectionException, // 08000
        PostgresErrorCodes.SqlClientUnableToEstablishSqlConnection, // 08001
        PostgresErrorCodes.ConnectionDoesNotExist, // 08003
        PostgresErrorCodes.SqlServerRejectedEstablishmentOfSqlConnection, // 08004
        PostgresErrorCodes.ConnectionFailure, // 08006
        PostgresErrorCodes.TransactionResolutionUnknown, // 08007
        PostgresErrorCodes.AdminShutdown, // 57P01
        PostgresErrorCodes.CrashShutdown, // 57P02
        PostgresErrorCodes.CannotConnectNow, // 57P03
    };

    [Theory]
    [MemberData(nameof(DependencySqlStates))]
    public void SharedDependencyStates_AreDependencyUnavailable(string sqlState)
    {
        Assert.True(DriverDbErrors.IsConnectionFailure(Pg(sqlState)));
        Assert.True(DriverDbErrors.IsConnectionFailure(
            new DbUpdateException("save failed", Pg(sqlState))));
    }

    [Fact]
    public void ServerSideTimeoutWithoutCallerCancel_IsDependencyUnavailable()
    {
        Assert.True(DriverDbErrors.IsConnectionFailure(Pg(PostgresErrorCodes.QueryCanceled)));
        Assert.False(DriverDbErrors.IsCallerCanceledQuery(Pg(PostgresErrorCodes.QueryCanceled), default));
    }

    [Fact]
    public void QueryCanceledWithCallerCanceled_StaysCallerCancellation()
    {
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        var pg = Pg(PostgresErrorCodes.QueryCanceled);
        Assert.False(DriverDbErrors.IsConnectionFailure(pg, cts.Token));
        Assert.True(DriverDbErrors.IsCallerCanceledQuery(pg, cts.Token));
    }

    public static TheoryData<string> LoudSqlStates => new()
    {
        PostgresErrorCodes.UniqueViolation, // 23505 without the history name stays loud
        PostgresErrorCodes.UndefinedTable, // 42P01
        PostgresErrorCodes.NotNullViolation, // 23502
        PostgresErrorCodes.ForeignKeyViolation, // 23503
        PostgresErrorCodes.CheckViolation, // 23514
        PostgresErrorCodes.StringDataRightTruncation, // 22001
        PostgresErrorCodes.ProtocolViolation, // 08P01
        PostgresErrorCodes.DeadlockDetected, // 40P01
    };

    [Theory]
    [MemberData(nameof(LoudSqlStates))]
    public void BugClassStates_StayLoud(string sqlState)
    {
        Assert.False(DriverDbErrors.IsConnectionFailure(Pg(sqlState)));
        Assert.False(DriverDbErrors.IsUniqueViolationOn(
            PgConflict(sqlState, DriverDbContext.HistoryPkName), "UQ_some_other_table"));
    }

    [Fact]
    public void HistoryIdentityConflict_MapsOnlyHistoryPk()
    {
        var history = new DbUpdateException("history conflict",
            PgConflict(PostgresErrorCodes.UniqueViolation, DriverDbContext.HistoryPkName));
        Assert.True(ReserveDriverService.IsHistoryIdentityConflict(history));
        Assert.True(DriverDbErrors.IsUniqueViolationOn(history, DriverDbContext.HistoryPkName));
        Assert.False(ReserveDriverService.IsReservationIdentityConflict(history));
        Assert.False(ReserveDriverService.IsActiveTripConflict(history));
        Assert.False(DriverDbErrors.IsConnectionFailure(history));
    }

    [Fact]
    public void ReservationIdentityConflict_NotHistoryConflict()
    {
        var current = new DbUpdateException("reservation conflict",
            PgConflict(PostgresErrorCodes.UniqueViolation, DriverDbContext.ReservationUniqueName));
        Assert.True(ReserveDriverService.IsReservationIdentityConflict(current));
        Assert.False(ReserveDriverService.IsHistoryIdentityConflict(current));
    }

    [Fact]
    public void UnexpectedUniqueViolation_IsNeitherHistoryConflictNorDependency()
    {
        // An unknown 23505 constraint must not collapse into the history
        // arbiter, an ordinary conflict, or a dependency outcome.
        var ex = new DbUpdateException("unexpected unique",
            PgConflict(PostgresErrorCodes.UniqueViolation, "UQ_some_other_table"));
        Assert.False(ReserveDriverService.IsHistoryIdentityConflict(ex));
        Assert.False(ReserveDriverService.IsReservationIdentityConflict(ex));
        Assert.False(ReserveDriverService.IsActiveTripConflict(ex));
        Assert.False(DriverDbErrors.IsConnectionFailure(ex));
    }

    [Fact]
    public void BareProgrammingError_IsNotDependency()
    {
        Assert.False(DriverDbErrors.IsConnectionFailure(new InvalidOperationException("bug")));
        Assert.False(DriverDbErrors.IsConnectionFailure(new ArgumentException("bug")));
    }
}
