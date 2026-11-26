using System.Text;
using System.Text.Json;

namespace Trip.Api;

// Monotonic time seam for the snapshot stream. Production uses the wall
// clock; unit tests advance a deterministic clock instead of sleeping.
public interface ITripStreamClock
{
    DateTime UtcNow { get; }

    Task DelayAsync(TimeSpan delay, CancellationToken ct);
}

public sealed class SystemTripStreamClock : ITripStreamClock
{
    public DateTime UtcNow => DateTime.UtcNow;

    public Task DelayAsync(TimeSpan delay, CancellationToken ct) => Task.Delay(delay, ct);
}

public sealed record TripSnapshotStreamOptions(
    TimeSpan PollInterval,
    TimeSpan HeartbeatInterval,
    TimeSpan MaxDuration)
{
    // One authoritative row read per second; heartbeat every 15 s; every
    // connection is closed after ten minutes so a leaked client cannot pin a
    // database read loop forever.
    public static TripSnapshotStreamOptions Default { get; } = new(
        TimeSpan.FromSeconds(1), TimeSpan.FromSeconds(15), TimeSpan.FromMinutes(10));
}

// Server-sent snapshot stream. Emits the initial canonical snapshot
// immediately, then only when the Trip's statusVersion advances (duplicate
// polls are silent), with an empty heartbeat frame every 15 s. Terminal
// states and client disconnects end the stream; the ten-minute bound is a
// final backstop. The payload is exactly TripSnapshotDto and therefore adds
// no internal keys, PIN, or authority material that the snapshot read does
// not already expose.
public static class TripSnapshotStream
{
    public const string SnapshotEvent = "snapshot";
    public const string HeartbeatEvent = "heartbeat";

    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    private static readonly byte[] HeartbeatFrame =
        Encoding.UTF8.GetBytes($"event: {HeartbeatEvent}\ndata: {{}}\n\n");

    public static async Task RunAsync(
        Stream body,
        TripSnapshotDto initial,
        Func<CancellationToken, Task<TripSnapshotDto?>> readSnapshot,
        ITripStreamClock clock,
        TripSnapshotStreamOptions options,
        CancellationToken ct)
    {
        await WriteSnapshotAsync(body, initial, ct).ConfigureAwait(false);

        // A subscriber that connects after completion still receives the
        // canonical terminal snapshot once; then the stream ends.
        if (IsTerminal(initial.State)) return;

        var startedAt = clock.UtcNow;
        var nextHeartbeatAt = startedAt + options.HeartbeatInterval;
        var lastVersion = initial.StatusVersion;

        while (!ct.IsCancellationRequested)
        {
            if (clock.UtcNow - startedAt >= options.MaxDuration) return;

            if (clock.UtcNow >= nextHeartbeatAt)
            {
                await body.WriteAsync(HeartbeatFrame, ct).ConfigureAwait(false);
                await body.FlushAsync(ct).ConfigureAwait(false);
                nextHeartbeatAt = clock.UtcNow + options.HeartbeatInterval;
            }

            await clock.DelayAsync(options.PollInterval, ct).ConfigureAwait(false);
            if (ct.IsCancellationRequested ||
                clock.UtcNow - startedAt >= options.MaxDuration) return;

            var snapshot = await readSnapshot(ct).ConfigureAwait(false);
            // Null means the row no longer exists or (for a Driver) the
            // assignment moved to another Driver. End without inventing state.
            if (snapshot is null) return;

            if (snapshot.StatusVersion != lastVersion)
            {
                await WriteSnapshotAsync(body, snapshot, ct).ConfigureAwait(false);
                lastVersion = snapshot.StatusVersion;
            }

            if (IsTerminal(snapshot.State)) return;
        }
    }

    private static async Task WriteSnapshotAsync(
        Stream body, TripSnapshotDto snapshot, CancellationToken ct)
    {
        var json = JsonSerializer.Serialize(snapshot, Json);
        var frame = Encoding.UTF8.GetBytes($"event: {SnapshotEvent}\ndata: {json}\n\n");
        await body.WriteAsync(frame, ct).ConfigureAwait(false);
        await body.FlushAsync(ct).ConfigureAwait(false);
    }

    private static bool IsTerminal(string state) =>
        state is "COMPLETED" or "CANCELLED" or "MATCH_FAILED";
}
