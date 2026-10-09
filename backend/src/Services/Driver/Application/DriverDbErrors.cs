using Npgsql;

namespace Driver.Application;

/// <summary>
/// Shared PostgreSQL failure taxonomy for the W7 Driver-owned application
/// services (B-W07 Slice 1). Same contract as the W6
/// <c>ReserveDriverService</c> classifiers: explicit SQLSTATE allowlist for
/// <c>DependencyUnavailable</c>, caller-cancellation precedence, narrow
/// 23505-by-constraint-name arbitration, everything else loud. New services
/// share this unit so the taxonomy cannot drift between Reserve / Release /
/// GoOffline / Query paths; the W6 service keeps its own identical copies
/// untouched (zero regression surface on the frozen primitive).
/// </summary>
internal static class DriverDbErrors
{
    internal static readonly HashSet<string> DependencySqlStates = new(StringComparer.Ordinal)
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
        PostgresErrorCodes.QueryCanceled, // 57014: only when the caller did not cancel
    };

    internal static bool IsConnectionFailure(Exception ex) => IsConnectionFailure(ex, default);

    internal static bool IsConnectionFailure(Exception ex, CancellationToken ct)
    {
        var current = ex;
        var sawNpgsql = false;
        while (current is not null)
        {
            if (current is PostgresException pg)
            {
                if (DependencySqlStates.Contains(pg.SqlState ?? string.Empty) &&
                    !(string.Equals(pg.SqlState, PostgresErrorCodes.QueryCanceled, StringComparison.Ordinal) &&
                      ct.IsCancellationRequested))
                    return true;
                return false;
            }

            if (current is NpgsqlException)
                sawNpgsql = true;
            if (current is TimeoutException && current.GetType() == typeof(TimeoutException))
                sawNpgsql = true;
            current = current.InnerException;
        }

        return sawNpgsql;
    }

    internal static bool IsCallerCanceledQuery(Exception ex, CancellationToken ct) =>
        ct.IsCancellationRequested &&
        string.Equals(FindPostgresException(ex)?.SqlState, PostgresErrorCodes.QueryCanceled, StringComparison.Ordinal);

    /// <summary>
    /// Narrow 23505 arbitration: only the named history-PK/unique constraint
    /// maps here. Any other 23505 (or any other class) stays loud — never a
    /// generic dependency outcome, never a collapsed business conflict.
    /// </summary>
    internal static bool IsUniqueViolationOn(Exception ex, string constraintName)
    {
        var pg = FindPostgresException(ex);
        return pg is not null &&
            string.Equals(pg.SqlState, PostgresErrorCodes.UniqueViolation, StringComparison.Ordinal) &&
            string.Equals(pg.ConstraintName, constraintName, StringComparison.Ordinal);
    }

    internal static PostgresException? FindPostgresException(Exception ex)
    {
        var current = ex;
        while (current is not null)
        {
            if (current is PostgresException pg)
                return pg;
            current = current.InnerException;
        }

        return null;
    }
}
