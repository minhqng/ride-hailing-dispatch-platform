namespace Matching.Infrastructure;

/// <summary>Process-local backpressure only. Durable reservation identity and
/// reconciliation remain owned by the attempt ledger and Driver authority.</summary>
public sealed class DriverAuthorityCircuitBreaker
{
    public const int DefaultFailureThreshold = 5;
    public static readonly TimeSpan DefaultOpenDuration = TimeSpan.FromSeconds(10);
    private readonly object _gate = new();
    private readonly TimeProvider _clock;
    private readonly int _failureThreshold;
    private readonly TimeSpan _openDuration;
    private int _consecutiveFailures;
    private DateTimeOffset? _openUntil;
    private long _generation;
    private bool _probeInFlight;

    public DriverAuthorityCircuitBreaker(TimeProvider? clock = null,
        int failureThreshold = DefaultFailureThreshold, TimeSpan? openDuration = null)
    {
        if (failureThreshold < 1) throw new ArgumentOutOfRangeException(nameof(failureThreshold));
        _clock = clock ?? TimeProvider.System;
        _failureThreshold = failureThreshold;
        _openDuration = openDuration ?? DefaultOpenDuration;
        if (_openDuration <= TimeSpan.Zero) throw new ArgumentOutOfRangeException(nameof(openDuration));
    }

    public bool TryEnter(out Admission? admission, out string reason)
    {
        lock (_gate)
        {
            admission = null;
            if (_openUntil is { } until && _clock.GetUtcNow() < until)
            { reason = "circuit-open"; return false; }
            if (_probeInFlight)
            { reason = "circuit-half-open-busy"; return false; }
            var probe = _openUntil is not null;
            if (probe) { _probeInFlight = true; _generation++; }
            admission = new Admission(this, _generation, probe);
            reason = probe ? "half-open-probe" : "closed";
            return true;
        }
    }

    private void Complete(long generation, bool probe, bool? success)
    {
        lock (_gate)
        {
            if (generation != _generation) return;
            if (success is null)
            {
                if (probe) { _probeInFlight = false; _generation++; }
                return;
            }
            if (success.Value)
            {
                _consecutiveFailures = 0;
                if (probe) { _openUntil = null; _probeInFlight = false; _generation++; }
                return;
            }
            if (!probe && ++_consecutiveFailures < _failureThreshold) return;
            _consecutiveFailures = 0;
            _openUntil = _clock.GetUtcNow() + _openDuration;
            _probeInFlight = false;
            _generation++;
        }
    }

    /// <summary>One completion, bound to its owner and generation. Disposal is
    /// cancellation, never success, and cannot release another probe.</summary>
    public sealed class Admission : IDisposable
    {
        private readonly DriverAuthorityCircuitBreaker _owner;
        private readonly long _generation;
        private readonly bool _probe;
        private int _completed;
        internal Admission(DriverAuthorityCircuitBreaker owner, long generation, bool probe)
        { _owner = owner; _generation = generation; _probe = probe; }
        public void Success() => Finish(true);
        public void Failure() => Finish(false);
        public void Dispose() => Finish(null);
        private void Finish(bool? success)
        {
            if (Interlocked.Exchange(ref _completed, 1) == 0)
                _owner.Complete(_generation, _probe, success);
        }
    }

    public bool IsOpen
    {
        get { lock (_gate) return _openUntil is { } until && _clock.GetUtcNow() < until; }
    }
}
