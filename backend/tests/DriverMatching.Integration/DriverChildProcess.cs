using System.Diagnostics;
using System.Text;

namespace DriverMatching.Integration;

internal sealed class DriverChildProcess : IAsyncDisposable
{
    private readonly Process process;
    private readonly CancellationTokenSource readers = new();
    private readonly Capture output;
    private readonly Capture errors;
    private readonly Action terminate;
    private readonly object cleanupLock = new();
    private Task<string>? cleanup;

    internal DriverChildProcess(Process process, Action? terminate = null)
    {
        this.process = process;
        this.terminate = terminate ?? (() => process.Kill(entireProcessTree: true));
        output = new(process.StandardOutput, readers.Token);
        errors = new(process.StandardError, readers.Token);
    }

    internal bool ReadersCompleted => output.Completion.IsCompleted && errors.Completion.IsCompleted;

    internal static ProcessStartInfo StartInfo()
    {
        var output = new DirectoryInfo(Path.GetDirectoryName(typeof(DriverChildProcess).Assembly.Location)!);
        var configuration = output.Parent;
        if (configuration?.Parent?.Name != "bin")
            throw new InvalidOperationException($"Cannot infer build configuration/framework from test output '{output.FullName}'.");

        var backend = output;
        while (backend is not null && !File.Exists(Path.Combine(backend.FullName, "src", "Services", "Driver", "Driver.csproj")))
            backend = backend.Parent;
        if (backend is null)
            throw new DirectoryNotFoundException($"Cannot find backend repository layout above test output '{output.FullName}'.");

        var directory = Path.Combine(backend.FullName, "src", "Services", "Driver", "bin", configuration.Name, output.Name);
        var dll = Path.Combine(directory, "Driver.dll");
        foreach (var required in new[] { dll, Path.Combine(directory, "Driver.runtimeconfig.json") })
            if (!File.Exists(required))
                throw new FileNotFoundException($"Required Driver child output is missing. Build Driver with configuration '{configuration.Name}' and framework '{output.Name}': {required}", required);

        return new ProcessStartInfo("dotnet")
        {
            ArgumentList = { dll }, WorkingDirectory = directory,
            UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true
        };
    }

    internal async Task WaitForAckAsync(Task ack)
    {
        try
        {
            using var stopWait = new CancellationTokenSource();
            var exited = process.WaitForExitAsync(stopWait.Token);
            try
            {
                await Task.WhenAny(ack, exited).WaitAsync(TimeSpan.FromSeconds(12));
                // Observe a completed ACK failure even when child exit is also observable.
                if (ack.IsCompleted) await ack;
                if (exited.IsCompleted || process.HasExited)
                    throw new InvalidOperationException("Driver child exited before successful ACK/exit arbitration; proxy publisher Basic.Ack does not establish child survival.");
                await ack;
                if (exited.IsCompleted || process.HasExited)
                    throw new InvalidOperationException("Driver child exited during proxy publisher Basic.Ack observation.");
                Console.WriteLine($"Driver child pid={process.Id}: proxy observed publisher Basic.Ack.");
            }
            finally
            {
                stopWait.Cancel();
                try { await exited; }
                catch (OperationCanceledException) when (stopWait.IsCancellationRequested) { }
            }
        }
        catch (Exception error)
        {
            string details;
            try { details = await CleanupAsync(); }
            catch (Exception secondary) { details = $"cleanup incomplete: {secondary}"; }
            throw new InvalidOperationException(
                $"Driver child failed while waiting up to 12 seconds for proxy publisher Basic.Ack. " +
                $"DLL='{process.StartInfo.ArgumentList.FirstOrDefault()}'; pid={process.Id}; {details}\n" +
                $"stdout:\n{output.Text}\nstderr:\n{errors.Text}", error);
        }
    }

    internal Task<string> CleanupAsync()
    {
        lock (cleanupLock) return cleanup ??= CleanupCoreAsync();
    }

    private async Task<string> CleanupCoreAsync()
    {
        var notes = new List<string>();
        try
        {
            if (!process.HasExited)
            {
                terminate();
                notes.Add("termination requested for owned child tree.");
            }
        }
        catch (Exception error) { notes.Add($"terminate: {error}"); }

        using (var reap = new CancellationTokenSource(TimeSpan.FromSeconds(2)))
        {
            try { await process.WaitForExitAsync(reap.Token); }
            catch (Exception error) { notes.Add($"parent reap incomplete: {error}"); }
        }
        try { notes.Add(process.HasExited ? $"exit code={process.ExitCode}." : "parent termination incomplete."); }
        catch (Exception error) { notes.Add($"exit status unavailable: {error}"); }

        var drain = Task.WhenAll(output.Completion, errors.Completion);
        try { await drain.WaitAsync(TimeSpan.FromSeconds(1)); }
        catch (TimeoutException)
        {
            notes.Add("pipe EOF deadline exceeded (1 second); cancelling owned readers.");
            readers.Cancel();
            try { await drain.WaitAsync(TimeSpan.FromSeconds(1)); }
            catch (TimeoutException)
            {
                foreach (var stream in new[] { process.StandardOutput, process.StandardError })
                    try { stream.BaseStream.Dispose(); }
                    catch (Exception error) { notes.Add($"pipe close: {error}"); }
                try { await drain.WaitAsync(TimeSpan.FromSeconds(1)); }
                catch (TimeoutException) { notes.Add("reader cleanup incomplete after cancellation and pipe close."); }
            }
        }
        notes.Add($"readers completed={ReadersCompleted}; stdout: {output.Status}; stderr: {errors.Status}");
        return string.Join("\n", notes);
    }

    public async ValueTask DisposeAsync()
    {
        // Cleanup has one owner and never replaces an exception from the test body.
        try { Console.WriteLine(await CleanupAsync()); }
        catch (Exception error) { Console.WriteLine($"Driver child cleanup incomplete: {error}"); }
        readers.Dispose();
    }

    private sealed class Capture
    {
        private const int Limit = 32 * 1024;
        private readonly StringBuilder text = new();
        private readonly object gate = new();
        private string status = "reading";
        internal Task Completion { get; }
        internal string Text { get { lock (gate) return text.ToString(); } }
        internal string Status { get { lock (gate) return status; } }

        internal Capture(StreamReader stream, CancellationToken token) => Completion = ReadAsync(stream, token);

        private async Task ReadAsync(StreamReader stream, CancellationToken token)
        {
            var buffer = new char[4096];
            long count = 0;
            try
            {
                int read;
                while ((read = await stream.ReadAsync(buffer.AsMemory(), token)) != 0)
                {
                    count += read;
                    lock (gate) text.Append(buffer, 0, Math.Min(read, Limit - text.Length));
                }
                lock (gate) status = $"EOF; characters={count}; retained={text.Length}";
            }
            catch (Exception error)
            {
                // The owned task always completes; partial output and reader failures remain diagnostic.
                lock (gate) status = $"{error.GetType().Name}: {error.Message}; characters={count}; retained={text.Length}";
            }
        }
    }
}
