using System.Diagnostics;

namespace DriverMatching.Integration;

public sealed class DriverChildProcessTests
{
    [Fact]
    public async Task ActualDriverEarlyExitReportsCodeAndStreamsBeforeAckTimeout()
    {
        var start = DriverChildProcess.StartInfo();
        // The real host rejects an enabled isolated relay outside its dedicated test environment.
        start.Environment["DOTNET_ENVIRONMENT"] = "Production";
        start.Environment["ASPNETCORE_ENVIRONMENT"] = "Production";
        start.Environment["IsolatedOutboxRelay__Enabled"] = "true";
        using var process = Process.Start(start)!;
        await using var child = new DriverChildProcess(process);
        var ack = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var watch = Stopwatch.StartNew();
        try
        {
            var error = await Assert.ThrowsAsync<InvalidOperationException>(() =>
                child.WaitForAckAsync(ack.Task));
            Assert.True(process.HasExited);
            Assert.NotEqual(0, process.ExitCode);
            Assert.Contains($"exit code={process.ExitCode}", error.Message);
            Assert.Contains(start.ArgumentList[0], error.Message);
            Assert.Contains("stdout:", error.Message);
            Assert.Contains("stderr:", error.Message);
            Assert.Contains("Invalid isolated Outbox relay configuration.", error.Message);
            Assert.Contains("exited before", error.InnerException!.Message);
            Assert.True(watch.Elapsed < TimeSpan.FromSeconds(12), error.ToString());
            Console.WriteLine($"Actual Driver early exit detected in {watch.Elapsed.TotalSeconds:F3}s: {error}");
        }
        finally
        {
            await child.CleanupAsync();
        }
    }

    [Fact]
    public async Task ObservedActualDriverExitWinsOverLaterCompletedAckBarrier()
    {
        var start = DriverChildProcess.StartInfo();
        start.Environment["DOTNET_ENVIRONMENT"] = "Production";
        start.Environment["ASPNETCORE_ENVIRONMENT"] = "Production";
        start.Environment["IsolatedOutboxRelay__Enabled"] = "true";
        using var process = Process.Start(start)!;
        await using var child = new DriverChildProcess(process);
        await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(8));
        var ack = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        ack.SetResult(); // Arbitration barrier only; no broker publication is claimed.
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => child.WaitForAckAsync(ack.Task));
        Assert.Contains("exited", error.InnerException!.Message);
        Assert.Contains($"exit code={process.ExitCode}", error.Message);
    }

    [Fact]
    public async Task AckWinnerRechecksExitBeforeReturningFromHeldContinuation()
    {
        using var process = Shell("read gate; exit 17");
        await using var child = new DriverChildProcess(process);
        var ack = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var context = new HeldContinuation();
        var previous = SynchronizationContext.Current;
        Task active;
        try
        {
            SynchronizationContext.SetSynchronizationContext(context);
            active = child.WaitForAckAsync(ack.Task);
        }
        finally { SynchronizationContext.SetSynchronizationContext(previous); }
        ack.SetResult();
        var continuation = await context.Posted.Task.WaitAsync(TimeSpan.FromSeconds(5));
        await process.StandardInput.WriteLineAsync("exit");
        await process.StandardInput.FlushAsync();
        await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(5));
        continuation();
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => active);
        Assert.Contains("exited", error.InnerException!.Message);
        Assert.Contains("exit code=17", error.Message);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task CompletedAckFailureSurvivesConcurrentObservedExit(bool cancelled)
    {
        using var process = Shell("exit 17");
        await using var child = new DriverChildProcess(process);
        await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(5));
        var ack = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        if (cancelled) ack.SetCanceled(); else ack.SetException(new IOException("controlled ACK failure"));
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => child.WaitForAckAsync(ack.Task));
        if (cancelled) Assert.IsType<TaskCanceledException>(error.InnerException);
        else Assert.Equal("controlled ACK failure", Assert.IsType<IOException>(error.InnerException).Message);
        Assert.Contains("exit code=17", error.Message);
        Assert.True(child.ReadersCompleted);
    }

    [Fact]
    public async Task ParentExitWithInheritedPipesCancelsReadersWithinBudget()
    {
        // The test runner's init reaps this owned descendant after explicit termination below.
        using var process = Shell("sleep 30 & descendant=$!; echo $descendant > \"$1\"; exit 17", out var descendantFile);
        await using var child = new DriverChildProcess(process);
        Process? descendant = null;
        try
        {
            await process.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(5));
            descendant = Process.GetProcessById(int.Parse(await File.ReadAllTextAsync(descendantFile)));
            var watch = Stopwatch.StartNew();
            var error = await Assert.ThrowsAsync<InvalidOperationException>(() => child.WaitForAckAsync(new TaskCompletionSource().Task));
            Assert.Contains("exited", error.InnerException!.Message);
            Assert.Contains("exit code=17", error.Message);
            Assert.Contains("pipe EOF deadline exceeded", error.Message);
            Assert.Contains("OperationCanceledException", error.Message);
            Assert.True(child.ReadersCompleted);
            Assert.True(watch.Elapsed < TimeSpan.FromSeconds(6), error.ToString());
        }
        finally
        {
            if (descendant is not null)
            {
                if (!descendant.HasExited) descendant.Kill(entireProcessTree: true);
                await descendant.WaitForExitAsync().WaitAsync(TimeSpan.FromSeconds(5));
                descendant.Dispose();
            }
            File.Delete(descendantFile);
        }
    }

    [Fact]
    public async Task LargeBothPipeOutputIsDrainedAndDiagnosticsAreBounded()
    {
        using var process = Shell("head -c 1048576 /dev/zero; head -c 1048576 /dev/zero >&2; exit 19");
        await using var child = new DriverChildProcess(process);
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => child.WaitForAckAsync(new TaskCompletionSource().Task));
        Assert.Contains("exit code=19", error.Message);
        Assert.Contains("characters=1048576; retained=32768", error.Message);
        Assert.True(error.Message.Length < 70_000);
        Assert.True(child.ReadersCompleted);
    }

    [Fact]
    public async Task ExitAndConcurrentCleanupShareOneOwner()
    {
        using var process = Shell("read gate; exit 17");
        var terminations = 0;
        await using var child = new DriverChildProcess(process, () =>
        {
            Interlocked.Increment(ref terminations);
            process.StandardInput.WriteLine("exit");
            process.StandardInput.Flush();
        });
        var first = child.CleanupAsync();
        var second = child.CleanupAsync();
        Assert.Same(first, second);
        var result = await first.WaitAsync(TimeSpan.FromSeconds(6));
        Assert.Equal(1, terminations);
        Assert.Contains("exit code=17", result);
        Assert.True(child.ReadersCompleted);
    }

    [Fact]
    public async Task CleanupFaultRetainsPrimaryAckExceptionAndSecondaryDetails()
    {
        using var process = Shell("read gate; exit 17");
        await using var child = new DriverChildProcess(process, () =>
        {
            process.StandardInput.WriteLine("exit");
            process.StandardInput.Flush();
            throw new IOException("controlled cleanup failure");
        });
        var primary = new IOException("primary ACK failure");
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => child.WaitForAckAsync(Task.FromException(primary)));
        Assert.Same(primary, error.InnerException);
        Assert.Contains("controlled cleanup failure", error.Message);
        Assert.Contains("exit code=17", error.Message);
        Assert.True(child.ReadersCompleted);
    }

    [Fact]
    public async Task AckCancellationAndFinallyCleanupShareOneOwner()
    {
        using var process = Shell("read gate; exit 17");
        var terminations = 0;
        await using var child = new DriverChildProcess(process, () =>
        {
            Interlocked.Increment(ref terminations);
            process.StandardInput.WriteLine("exit");
            process.StandardInput.Flush();
        });
        var ack = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var active = child.WaitForAckAsync(ack.Task);
        ack.SetCanceled();
        var cleanup = child.CleanupAsync();
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => active);
        Assert.IsType<TaskCanceledException>(error.InnerException);
        Assert.Same(cleanup, child.CleanupAsync());
        Assert.Equal(1, terminations);
        Assert.True(process.HasExited);
        Assert.True(child.ReadersCompleted);
    }

    [Fact]
    public async Task ReaderFailureDoesNotReplacePrimaryAckCancellation()
    {
        using var process = Shell("read gate; exit 17");
        process.StandardOutput.Dispose();
        process.StandardError.Dispose();
        await using var child = new DriverChildProcess(process);
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => child.WaitForAckAsync(Task.FromCanceled(cancellation.Token)));
        Assert.IsType<TaskCanceledException>(error.InnerException);
        Assert.Contains("ObjectDisposedException", error.Message);
        Assert.True(child.ReadersCompleted);
        Assert.Contains("readers completed=True", await child.CleanupAsync());
    }

    private sealed class HeldContinuation : SynchronizationContext
    {
        internal TaskCompletionSource<Action> Posted { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public override void Post(SendOrPostCallback callback, object? state) => Posted.SetResult(() => callback(state));
    }

    private static Process Shell(string script) => Shell(script, out _);

    private static Process Shell(string script, out string descendantFile)
    {
        descendantFile = Path.Combine(Path.GetTempPath(), $"driver-child-{Guid.NewGuid():N}.pid");
        var start = new ProcessStartInfo("/bin/sh")
        {
            ArgumentList = { "-c", script, "driver-child-fixture", descendantFile },
            UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true,
            RedirectStandardInput = true
        };
        return Process.Start(start)!;
    }
}
