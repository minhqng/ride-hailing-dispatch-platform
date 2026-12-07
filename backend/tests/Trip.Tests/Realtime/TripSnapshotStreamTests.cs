using System.Text;
using System.Text.Json;
using Trip.Api;

namespace Trip.Tests.Realtime;

// Deterministic proofs for the SSE state machine: initial snapshot, version
// dedupe, heartbeat framing/cadence, terminal close, missing-row close and
// the ten-minute backstop. No host, database, clock or Docker is involved:
// the stream writes to a MemoryStream and time only moves when the fake
// clock is asked to delay.
public sealed class TripSnapshotStreamTests
{
    private static readonly Guid TripId = Guid.Parse("11111111-1111-1111-1111-111111111111");

    [Fact]
    public async Task first_frame_is_snapshot_and_initial_terminal_state_closes_immediately()
    {
        var clock = new StepClock();
        using var body = new MemoryStream();
        var reads = 0;

        await TripSnapshotStream.RunAsync(
            body,
            Snapshot(7, "COMPLETED"),
            _ =>
            {
                reads++;
                throw new InvalidOperationException("A terminal Trip must not be polled.");
            },
            clock,
            Options(TimeSpan.FromSeconds(5)),
            CancellationToken.None);

        var frame = Assert.Single(Frames(body));
        Assert.Equal("snapshot", frame.Event);
        Assert.Equal(7, Version(frame));
        Assert.Equal(0, reads);
        Assert.Equal(0, clock.Delays);
    }

    [Fact]
    public async Task duplicate_status_versions_are_not_emitted_again()
    {
        var clock = new StepClock();
        using var body = new MemoryStream();
        var versions = new Queue<long>([1, 2, 2, 2, 2, 2]);
        var reads = 0;

        await TripSnapshotStream.RunAsync(
            body,
            Snapshot(1),
            _ =>
            {
                reads++;
                var version = versions.Count > 0 ? versions.Dequeue() : 2;
                return Task.FromResult<TripSnapshotDto?>(Snapshot(version));
            },
            clock,
            Options(TimeSpan.FromSeconds(5)),
            CancellationToken.None);

        var snapshots = Frames(body).Where(f => f.Event == "snapshot").ToList();
        Assert.Equal(2, snapshots.Count);
        Assert.Equal([1L, 2L], snapshots.Select(Version).ToArray());
        // Polls at t=1..4 s; the t=5 s boundary closes the stream instead of
        // performing another read.
        Assert.Equal(4, reads);
    }

    [Fact]
    public async Task heartbeat_is_empty_json_and_fires_every_fifteen_seconds()
    {
        var clock = new StepClock();
        using var body = new MemoryStream();

        await TripSnapshotStream.RunAsync(
            body,
            Snapshot(1),
            _ => Task.FromResult<TripSnapshotDto?>(Snapshot(1)),
            clock,
            Options(TimeSpan.FromSeconds(31)),
            CancellationToken.None);

        var frames = Frames(body);
        Assert.Single(frames, f => f.Event == "snapshot" && Version(f) == 1);
        var heartbeats = frames.Where(f => f.Event == "heartbeat").ToList();
        Assert.Equal(2, heartbeats.Count); // t=15 s and t=30 s
        Assert.All(heartbeats, frame => Assert.Equal("{}", frame.Data));
        Assert.Equal("snapshot", frames[0].Event);
    }

    // CROSS-BOUNDARY CONTRACT, pinned on each side with no shared project: this
    // stream's shipped heartbeat is the counterpart of the Android SSE read
    // bound `TransportConfig.eventStreamReadTimeoutSeconds`
    // (android/data/src/main/java/dev/ridehailing/mobile/data/config/
    // TransportConfig.kt: `DEFAULT_EVENT_STREAM_READ_TIMEOUT_SECONDS = 45L`,
    // `SERVER_EVENT_HEARTBEAT_SECONDS = 15L`). A Trip stream is idle whenever
    // the Trip is idle, so on a quiet ride the heartbeat is the only traffic on
    // the wire. If this interval ever reaches or exceeds the client read bound,
    // the client tears down a healthy stream and reconnects in a loop — the
    // exact defect this milestone fixed. The Android constant is only a mirror
    // of the server value and cannot detect the drift by itself, so the fact is
    // pinned here where a server-only change fails: RAISING THIS INTERVAL
    // REQUIRES RAISING THE ANDROID READ BOUND IN THE SAME CHANGE.
    [Fact]
    public void production_stream_default_heartbeat_stays_within_the_event_stream_read_bound()
    {
        // The value the deployed host actually resolves: Program registers
        // TripSnapshotStreamOptions.Default and no configuration overrides it.
        Assert.Equal(TimeSpan.FromSeconds(15), TripSnapshotStreamOptions.Default.HeartbeatInterval);

        // The counterpart bound, restated here on purpose. Keep in sync with
        // TransportConfig.DEFAULT_EVENT_STREAM_READ_TIMEOUT_SECONDS (45 s).
        var clientEventStreamReadBound = TimeSpan.FromSeconds(45);
        Assert.True(TripSnapshotStreamOptions.Default.HeartbeatInterval < clientEventStreamReadBound,
            "The stream heartbeat must stay below the Android SSE read bound; otherwise a quiet " +
            "Trip stream is closed by the client and reconnects in a loop.");

        // Both intervals are TimeSpans in the same positional constructor, so a
        // swapped pair compiles. A heartbeat that is not slower than the poll
        // cadence would also stop being the only frame on a quiet wire.
        Assert.True(TripSnapshotStreamOptions.Default.HeartbeatInterval >
            TripSnapshotStreamOptions.Default.PollInterval);
    }

    [Fact]
    public async Task terminal_snapshot_is_emitted_then_stream_closes()
    {
        var clock = new StepClock();
        using var body = new MemoryStream();
        var reads = 0;

        await TripSnapshotStream.RunAsync(
            body,
            Snapshot(1),
            _ =>
            {
                reads++;
                if (reads > 1)
                    throw new InvalidOperationException("Terminal state must stop polling.");
                return Task.FromResult<TripSnapshotDto?>(Snapshot(2, "COMPLETED"));
            },
            clock,
            Options(TimeSpan.FromMinutes(1)),
            CancellationToken.None);

        var snapshots = Frames(body).Where(f => f.Event == "snapshot").ToList();
        Assert.Equal([1L, 2L], snapshots.Select(Version).ToArray());
        Assert.Equal(1, reads);
        Assert.Equal(1, clock.Delays);
    }

    [Fact]
    public async Task missing_snapshot_closes_stream_without_extra_event()
    {
        var clock = new StepClock();
        using var body = new MemoryStream();

        await TripSnapshotStream.RunAsync(
            body,
            Snapshot(1),
            _ => Task.FromResult<TripSnapshotDto?>(null),
            clock,
            Options(TimeSpan.FromMinutes(1)),
            CancellationToken.None);

        Assert.Equal([1L], Frames(body).Where(f => f.Event == "snapshot").Select(Version).ToArray());
        Assert.Equal(1, clock.Delays);
    }

    [Fact]
    public async Task stream_stops_at_max_duration_bound()
    {
        var clock = new StepClock();
        using var body = new MemoryStream();
        var reads = 0;

        await TripSnapshotStream.RunAsync(
            body,
            Snapshot(1),
            _ =>
            {
                reads++;
                return Task.FromResult<TripSnapshotDto?>(Snapshot(1));
            },
            clock,
            Options(TimeSpan.FromSeconds(3)),
            CancellationToken.None);

        Assert.Equal(2, reads); // polls at t=1,2 s; the t=3 s bound closes first
        Assert.Equal(3, clock.Delays);
    }

    private static TripSnapshotStreamOptions Options(TimeSpan maxDuration) =>
        new(TimeSpan.FromSeconds(1), TimeSpan.FromSeconds(15), maxDuration);

    private static TripSnapshotDto Snapshot(long version, string state = "IN_PROGRESS") => new(
        TripId,
        state,
        version,
        new GeoDto(10.772, 106.698),
        new GeoDto(10.818, 106.652),
        new FareDto(50_000, "VND", "p0-v1", DateTime.UnixEpoch),
        0,
        null,
        null,
        false,
        DateTime.UnixEpoch,
        DateTime.UnixEpoch);

    private static long Version(Frame frame) =>
        JsonDocument.Parse(frame.Data).RootElement.GetProperty("statusVersion").GetInt64();

    private static List<Frame> Frames(MemoryStream body)
    {
        var text = Encoding.UTF8.GetString(body.ToArray());
        return text.Split("\n\n", StringSplitOptions.RemoveEmptyEntries)
            .Select(block =>
            {
                var lines = block.Split('\n');
                var evt = lines.Single(x => x.StartsWith("event: ", StringComparison.Ordinal))[7..];
                var data = lines.Single(x => x.StartsWith("data: ", StringComparison.Ordinal))[6..];
                return new Frame(evt, data);
            })
            .ToList();
    }

    private sealed record Frame(string Event, string Data);

    private sealed class StepClock : ITripStreamClock
    {
        public DateTime UtcNow { get; private set; } =
            new(2026, 1, 1, 0, 0, 0, DateTimeKind.Utc);

        public int Delays { get; private set; }

        public Task DelayAsync(TimeSpan delay, CancellationToken ct)
        {
            Delays++;
            UtcNow += delay;
            return Task.CompletedTask;
        }
    }
}
