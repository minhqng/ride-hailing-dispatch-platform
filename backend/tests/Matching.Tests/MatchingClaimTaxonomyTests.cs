using Matching.Application;
using Microsoft.EntityFrameworkCore;
using Npgsql;

namespace Matching.Tests;

// Claim taxonomy: narrow 23505 handling (only the round-claim partial index is
// contention) and explicit dependency allowlist. No containers.
public sealed class MatchingClaimTaxonomyTests
{
    private static PostgresException Pg(string sqlState) =>
        new("synthetic test error", "FATAL", "FATAL", sqlState);

    private static PostgresException PgConflict(string sqlState, string constraint) =>
        new("synthetic test error", "FATAL", "FATAL", sqlState,
            null, null, 0, 0, null, null, null, null, null, null, constraint, null, null, null);

    public static TheoryData<string> DependencySqlStates => new()
    {
        PostgresErrorCodes.ConnectionException,
        PostgresErrorCodes.SqlClientUnableToEstablishSqlConnection,
        PostgresErrorCodes.ConnectionDoesNotExist,
        PostgresErrorCodes.SqlServerRejectedEstablishmentOfSqlConnection,
        PostgresErrorCodes.ConnectionFailure,
        PostgresErrorCodes.TransactionResolutionUnknown,
        PostgresErrorCodes.AdminShutdown,
        PostgresErrorCodes.CrashShutdown,
        PostgresErrorCodes.CannotConnectNow,
    };

    [Theory]
    [MemberData(nameof(DependencySqlStates))]
    public void ClaimDependencyStates_AreDependency(string sqlState)
    {
        Assert.True(MatchingAttemptClaimService.IsConnectionFailure(Pg(sqlState)));
        Assert.True(MatchingAttemptClaimService.IsConnectionFailure(
            new DbUpdateException("save failed", Pg(sqlState))));
    }

    [Fact]
    public void ClaimQueryCanceled_WithoutCallerCancel_IsDependency()
    {
        Assert.True(MatchingAttemptClaimService.IsConnectionFailure(Pg(PostgresErrorCodes.QueryCanceled)));
    }

    [Fact]
    public void ClaimQueryCanceled_WithCallerCancel_StaysCancellation()
    {
        using var cts = new CancellationTokenSource();
        cts.Cancel();
        var pg = Pg(PostgresErrorCodes.QueryCanceled);
        Assert.False(MatchingAttemptClaimService.IsConnectionFailure(pg, cts.Token));
        Assert.True(MatchingAttemptClaimService.IsCallerCanceledQuery(pg, cts.Token));
    }

    public static TheoryData<string> LoudSqlStates => new()
    {
        PostgresErrorCodes.UniqueViolation,
        PostgresErrorCodes.UndefinedTable,
        PostgresErrorCodes.NotNullViolation,
        PostgresErrorCodes.ForeignKeyViolation,
        PostgresErrorCodes.CheckViolation,
        PostgresErrorCodes.StringDataRightTruncation,
        PostgresErrorCodes.ProtocolViolation,
        PostgresErrorCodes.DeadlockDetected,
    };

    [Theory]
    [MemberData(nameof(LoudSqlStates))]
    public void ClaimBugClassStates_StayLoud(string sqlState)
    {
        Assert.False(MatchingAttemptClaimService.IsConnectionFailure(Pg(sqlState)));
    }

    [Fact]
    public void OnlyRoundClaimIndex_IsContention()
    {
        var claimIdx = new DbUpdateException("c",
            PgConflict(PostgresErrorCodes.UniqueViolation,
                Matching.Infrastructure.Persistence.MatchingDbContext.RoundClaimIndexName));
        Assert.True(MatchingAttemptClaimService.IsRoundClaimConflict(claimIdx));

        foreach (var other in new[]
        {
            Matching.Infrastructure.Persistence.MatchingDbContext.RoundPkName,
            Matching.Infrastructure.Persistence.MatchingDbContext.AttemptPkName,
            Matching.Infrastructure.Persistence.MatchingDbContext.ReservationUniqueName,
            "unexpected_index",
        })
        {
            var ex = new DbUpdateException("c",
                PgConflict(PostgresErrorCodes.UniqueViolation, other));
            Assert.False(MatchingAttemptClaimService.IsRoundClaimConflict(ex));
        }
    }
}
