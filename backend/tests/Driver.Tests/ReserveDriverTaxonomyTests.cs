using Driver.Application;
using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Driver.Tests;

// Deterministic SQLSTATE taxonomy proofs (W5 taxonomy reused for the Driver
// boundary, §22): real Npgsql PostgresException objects classified by stable
// SqlState (and narrow constraint name for 23505) only — never by message
// text, never by IsTransient alone. No containers, no I/O.
public sealed class ReserveDriverTaxonomyTests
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
    public void ConnectionAndShutdownStates_AreDependencyUnavailable(string sqlState)
    {
        Assert.True(ReserveDriverService.IsConnectionFailure(Pg(sqlState)));
        Assert.True(ReserveDriverService.IsConnectionFailure(
            new DbUpdateException("save failed", Pg(sqlState))));
    }

    [Fact]
    public void ServerSideTimeoutWithoutCallerCancel_IsDependencyUnavailable()
    {
        Assert.True(ReserveDriverService.IsConnectionFailure(Pg(PostgresErrorCodes.QueryCanceled)));
        Assert.False(ReserveDriverService.IsCallerCanceledQuery(Pg(PostgresErrorCodes.QueryCanceled), default));
    }

    [Fact]
    public void QueryCanceledWithCallerCanceled_StaysCallerCancellation()
    {
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        var pg = Pg(PostgresErrorCodes.QueryCanceled);
        Assert.False(ReserveDriverService.IsConnectionFailure(pg, cts.Token));
        Assert.True(ReserveDriverService.IsCallerCanceledQuery(pg, cts.Token));
        Assert.False(ReserveDriverService.IsCallerCanceledQuery(pg, default));
    }

    public static TheoryData<string> LoudSqlStates => new()
    {
        PostgresErrorCodes.UniqueViolation, // 23505 (reservation/active-trip shapes converge narrowly, never dependency)
        PostgresErrorCodes.UndefinedTable, // 42P01
        PostgresErrorCodes.NotNullViolation, // 23502
        PostgresErrorCodes.ForeignKeyViolation, // 23503
        PostgresErrorCodes.CheckViolation, // 23514
        PostgresErrorCodes.StringDataRightTruncation, // 22001
        PostgresErrorCodes.ProtocolViolation, // 08P01: deliberately NOT an ordinary outage
        PostgresErrorCodes.DeadlockDetected, // 40P01: transient-marked but never this business outcome
    };

    [Theory]
    [MemberData(nameof(LoudSqlStates))]
    public void BugClassStates_StayLoud(string sqlState)
    {
        Assert.False(ReserveDriverService.IsConnectionFailure(Pg(sqlState)));
        Assert.False(ReserveDriverService.IsConnectionFailure(
            new DbUpdateException("save failed", Pg(sqlState))));
        Assert.False(ReserveDriverService.IsConnectionFailure(
            new InvalidOperationException("execution strategy", Pg(sqlState))));
    }

    [Fact]
    public void ReservationIdentityConflict_IsConflictNotDependency()
    {
        var ex = new DbUpdateException("reservation conflict",
            PgConflict(PostgresErrorCodes.UniqueViolation, DriverDbContext.ReservationUniqueName));
        Assert.True(ReserveDriverService.IsReservationIdentityConflict(ex));
        Assert.False(ReserveDriverService.IsActiveTripConflict(ex));
        Assert.False(ReserveDriverService.IsConnectionFailure(ex));
    }

    [Fact]
    public void ActiveTripConflict_IsConflictNotReplayNotDependency()
    {
        var ex = new DbUpdateException("active trip conflict",
            PgConflict(PostgresErrorCodes.UniqueViolation, DriverDbContext.ActiveTripIndexName));
        Assert.True(ReserveDriverService.IsActiveTripConflict(ex));
        Assert.False(ReserveDriverService.IsReservationIdentityConflict(ex));
        Assert.False(ReserveDriverService.IsConnectionFailure(ex));
    }

    [Fact]
    public void UnexpectedUniqueViolation_IsNeitherConflictNorDependency()
    {
        // An unknown 23505 constraint must not collapse into an ordinary
        // business conflict or a dependency outcome — it stays loud.
        var ex = new DbUpdateException("unexpected unique",
            PgConflict(PostgresErrorCodes.UniqueViolation, "UQ_some_other_table"));
        Assert.False(ReserveDriverService.IsReservationIdentityConflict(ex));
        Assert.False(ReserveDriverService.IsActiveTripConflict(ex));
        Assert.False(ReserveDriverService.IsConnectionFailure(ex));
    }

    [Fact]
    public void ExactTimeoutException_IsDependency_DerivedTimeoutIsNot()
    {
        Assert.True(ReserveDriverService.IsConnectionFailure(new TimeoutException("timed out")));
        Assert.False(ReserveDriverService.IsConnectionFailure(new DerivedTimeoutException()));
    }

    [Fact]
    public void BareProgrammingError_IsNotDependency()
    {
        Assert.False(ReserveDriverService.IsConnectionFailure(new InvalidOperationException("bug")));
        Assert.False(ReserveDriverService.IsConnectionFailure(new ArgumentException("bug")));
    }

    private sealed class DerivedTimeoutException : TimeoutException;
}
