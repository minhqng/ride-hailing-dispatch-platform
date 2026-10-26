using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Application;

public sealed class MarkTripCompletedService(DbContextOptions<DriverDbContext> options,
    TimeProvider clock, IDriverReservationProjection projection, ITripLifecycleAuthority authority)
{
    private readonly DriverTripLifecycleService _lifecycle = new(options, clock, projection, authority);
    public Task<DriverTripLifecycleOutcome> CompleteAsync(DriverTripLifecycleRequest request,
        CancellationToken ct = default) => _lifecycle.ExecuteAsync(DriverTripOperation.Complete, request, ct);
}
