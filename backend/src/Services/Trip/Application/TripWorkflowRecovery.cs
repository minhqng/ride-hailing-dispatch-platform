using Microsoft.EntityFrameworkCore;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

public sealed class TripWorkflowRecovery(DbContextOptions<TripDbContext> options)
{
    // No timeout is treated as payment failure/release success. A bounded wait
    // becomes durable, observable review with the SAME pending operation key.
    // Late authoritative replies still settle that operation normally.
    public async Task<int> MarkOverdueAsync(DateTime now, CancellationToken ct = default)
    {
        await using var db = new TripDbContext(options);
        return await db.Sagas.Where(x => (x.Status == "PENDING" || x.Status == "COMPENSATING") && x.DeadlineAt <= now)
            .ExecuteUpdateAsync(s => s.SetProperty(x => x.Status, "REQUIRES_REVIEW")
                // Keep a more specific known failure (e.g. AUTH_FAILED) instead of
                // overwriting all review displays with the generic timeout code.
                .SetProperty(x => x.FailureCode, x => x.FailureCode ?? "DEADLINE_OUTCOME_UNKNOWN")
                .SetProperty(x => x.DeadlineAt, (DateTime?)null)
                .SetProperty(x => x.StepVersion, x => x.StepVersion + 1)
                .SetProperty(x => x.UpdatedAt, now), ct);
    }
}
