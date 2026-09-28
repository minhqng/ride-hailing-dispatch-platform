using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Hosting;
using Notification;

namespace Notification.Tests;

// Foundation smoke test: proves the worker host starts and stops cleanly.
// The worker exposes no HTTP port by design.
public sealed class WorkerHostTests
{
    [Fact]
    public async Task Host_StartsAndStops()
    {
        using var host = Host.CreateDefaultBuilder()
            .ConfigureServices(services => services.AddHostedService<Worker>())
            .Build();
        await host.StartAsync();
        await host.StopAsync();
    }
}
