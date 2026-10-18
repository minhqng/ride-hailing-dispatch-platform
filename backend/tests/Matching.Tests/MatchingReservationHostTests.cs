using Matching.Application;
using Matching.Infrastructure;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;

namespace Matching.Tests;

public sealed class MatchingReservationHostTests
{
    [Fact]
    public async Task ProductionHost_RegistersDisabledPorts_AndStartsNoReservationWithoutPermission()
    {
        using var factory = new WebApplicationFactory<Program>().WithWebHostBuilder(builder =>
            builder.UseSetting("ConnectionStrings:MatchingDatabase",
                "Host=localhost;Port=1;Database=matching_db;Username=test-only;Timeout=1"));
        using var scope = factory.Services.CreateScope();
        Assert.IsType<UnavailableDriverReservationAuthority>(scope.ServiceProvider.GetRequiredService<IDriverReservationAuthority>());
        Assert.IsType<UnavailableCandidateStartGate>(scope.ServiceProvider.GetRequiredService<ICandidateStartGate>());
        var result = await scope.ServiceProvider.GetRequiredService<MatchingReservationExecutionService>()
            .StartAsync(Guid.NewGuid(), 7, 0);
        Assert.Equal(AttemptExecutionKind.NotPermitted, result.Kind);
        Assert.Null(result.Identity); // no DB connection or claim is required to deny
    }
}
