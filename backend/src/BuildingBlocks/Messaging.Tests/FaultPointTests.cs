using RideHailing.Messaging;

namespace Messaging.Tests;

public sealed class FaultPointTests
{
    [Fact]
    public void Production_cannot_enable_and_default_cannot_arm()
    {
        Assert.Throws<InvalidOperationException>(() => new FaultPointProvider("Production", true));
        Assert.Throws<InvalidOperationException>(() => new FaultPointProvider("Testing").Arm("point", TimeSpan.FromSeconds(1)));
    }

    [Theory]
    [InlineData("Production")]
    [InlineData("Staging")]
    [InlineData("Release")]
    [InlineData("Development")]
    public void Release_like_environments_cannot_enable_faultpoints(string environment)
    {
        Assert.Throws<InvalidOperationException>(() => new FaultPointProvider(environment, enabled: true));
    }

    [Theory]
    [InlineData("Testing")]
    [InlineData("Demo")]
    public async Task Only_testing_or_demo_environments_can_enable_explicit_faultpoints(string environment)
    {
        var faults = new FaultPointProvider(environment, enabled: true);
        var barrier = faults.Arm("release-gate", TimeSpan.FromSeconds(1));
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            faults.HitAsync("release-gate", cancellation.Token));
        Assert.True(barrier.Reached.IsCompletedSuccessfully);
    }

    [Fact]
    public void Fault_provider_has_no_configuration_or_ambient_enable_surface()
    {
        var constructors = typeof(FaultPointProvider).GetConstructors();
        var constructor = Assert.Single(constructors);
        var parameters = constructor.GetParameters();
        Assert.Equal(new[] { typeof(string), typeof(bool) }, parameters.Select(parameter => parameter.ParameterType).ToArray());
        Assert.True(parameters[1].HasDefaultValue);
        Assert.False((bool)parameters[1].DefaultValue!);
        Assert.Empty(typeof(FaultPointProvider).GetProperties(System.Reflection.BindingFlags.Public |
            System.Reflection.BindingFlags.Static));
    }
    [Fact]
    public async Task Barrier_signals_and_releases_once()
    {
        var faults = new FaultPointProvider("Testing", true);
        var barrier = faults.Arm(FaultPointProvider.AfterCommitBeforeAck, TimeSpan.FromSeconds(5));
        var hit = faults.HitAsync(FaultPointProvider.AfterCommitBeforeAck, default);
        await barrier.Reached.WaitAsync(TimeSpan.FromSeconds(2));
        Assert.False(hit.IsCompleted);
        barrier.Continue(); await hit;
        await faults.HitAsync(FaultPointProvider.AfterCommitBeforeAck, default);
    }
    [Fact]
    public async Task Barrier_has_bounded_timeout_and_honors_cancellation()
    {
        var faults = new FaultPointProvider("Testing", true);
        faults.Arm("timeout", TimeSpan.FromMilliseconds(20));
        await Assert.ThrowsAsync<TimeoutException>(() => faults.HitAsync("timeout", default));
        faults.Arm("cancel", TimeSpan.FromSeconds(5));
        using var stop = new CancellationTokenSource(); stop.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => faults.HitAsync("cancel", stop.Token));
    }
}
