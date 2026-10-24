using System.Data;
using System.Data.Common;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Npgsql;

namespace Driver.Tests;

internal static class MigrationConcurrencyProbe
{
    // A slow CI host must not turn a deterministic lock barrier into a false
    // failure. The barrier still succeeds only on the exact lock observation;
    // this bound is a failure guard, not a timing assertion.
    public static readonly TimeSpan Timeout = TimeSpan.FromSeconds(60);
    // The paused writer/gate must outlive the probe's failure guard so a probe
    // timeout can never release the very lock the probe is waiting for.
    public static readonly TimeSpan PauseTimeout = TimeSpan.FromMinutes(2);

    public static async Task WaitForBlockedAsync(string connectionString, string application,
        string table, int blockerPid, string mode)
    {
        await using var probe = new NpgsqlConnection(connectionString);
        await probe.OpenAsync();
        using var deadline = new CancellationTokenSource(Timeout);
        while (true)
        {
            await using var query = new NpgsqlCommand("""
                SELECT count(*) FROM pg_stat_activity a JOIN pg_locks l ON l.pid = a.pid
                WHERE a.application_name = $1 AND NOT l.granted AND l.relation = to_regclass($2)
                  AND $3 = ANY(pg_blocking_pids(a.pid)) AND l.mode = $4
                """, probe);
            query.Parameters.AddWithValue(application);
            query.Parameters.AddWithValue(table);
            query.Parameters.AddWithValue(blockerPid);
            query.Parameters.AddWithValue(mode);
            if ((long)(await query.ExecuteScalarAsync(deadline.Token))! > 0) return;
            // Poll without a tight spin: a Yield loop competes with the
            // migration's continuations for the test process thread pool.
            await Task.Delay(10, deadline.Token);
        }
    }

    public sealed class PauseWrite : SaveChangesInterceptor
    {
        public TaskCompletionSource<int> Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource Resume { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override async ValueTask<int> SavedChangesAsync(SaveChangesCompletedEventData data, int result,
            CancellationToken ct = default)
        {
            Entered.TrySetResult(((NpgsqlConnection)data.Context!.Database.GetDbConnection()).ProcessID);
            await Resume.Task.WaitAsync(PauseTimeout, ct);
            return result;
        }
    }

    public sealed class GuardProbe(string table, string[] lockOrder, bool pause = false) : DbCommandInterceptor
    {
        private readonly List<string> locks = [];
        private DbTransaction? transaction;
        public TaskCompletionSource<int> Entered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource Resume { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public override async ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(DbCommand command,
            CommandEventData data, InterceptionResult<int> result, CancellationToken ct = default)
        {
            var sql = command.CommandText.Trim().TrimEnd(';');
            if (lockOrder.Any(name => sql == $"LOCK TABLE {name} IN ACCESS EXCLUSIVE MODE"))
            {
                Assert.NotNull(command.Transaction);
                transaction ??= command.Transaction;
                Assert.Same(transaction, command.Transaction);
                locks.Add(sql);
            }
            // W10 adds a second down-migration epoch, so a full downgrade reaches
            // more than one post-lock guard in the same migration transaction.
            // Validate each guard against the locks acquired since the prior one.
            if (!sql.StartsWith("DO $$ BEGIN IF EXISTS (SELECT 1 FROM driver_", StringComparison.Ordinal) ||
                !sql.Contains($"FROM {table}", StringComparison.Ordinal))
                return result;

            Assert.Equal(lockOrder.Select(name => $"LOCK TABLE {name} IN ACCESS EXCLUSIVE MODE"), locks);
            Assert.Same(transaction, command.Transaction);
            Assert.Equal(IsolationLevel.ReadCommitted, command.Transaction!.IsolationLevel);
            Assert.DoesNotContain("LOCK TABLE", sql);
            // Inspect the actual session after the lock commands returned, before guard/DDL.
            await using var settings = new NpgsqlCommand("SHOW transaction_isolation",
                (NpgsqlConnection)command.Connection!, (NpgsqlTransaction)command.Transaction);
            Assert.Equal("read committed", await settings.ExecuteScalarAsync(ct));
            foreach (var name in lockOrder)
            {
                await using var owned = new NpgsqlCommand("SELECT count(*) FROM pg_locks WHERE pid = pg_backend_pid() AND relation = to_regclass($1) AND mode = 'AccessExclusiveLock' AND granted",
                    (NpgsqlConnection)command.Connection!, (NpgsqlTransaction)command.Transaction);
                owned.Parameters.AddWithValue(name);
                Assert.Equal(1L, await owned.ExecuteScalarAsync(ct));
            }
            locks.Clear();
            Entered.TrySetResult(((NpgsqlConnection)command.Connection!).ProcessID);
            if (pause) await Resume.Task.WaitAsync(PauseTimeout, ct);
            return result;
        }
    }
}
