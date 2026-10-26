using Driver.Infrastructure.Persistence;
using Microsoft.EntityFrameworkCore;

namespace Driver.Application;

public sealed class MarkTripStartedService(DbContextOptions<DriverDbContext> options,
    TimeProvider clock, IDriverReservationProjection projection, ITripLifecycleAuthority authority)
{
    private readonly DriverTripLifecycleService _lifecycle = new(options, clock, projection, authority);
    public Task<DriverTripLifecycleOutcome> StartAsync(DriverTripLifecycleRequest request,
        CancellationToken ct = default) => _lifecycle.ExecuteAsync(DriverTripOperation.Start, request, ct);
}
