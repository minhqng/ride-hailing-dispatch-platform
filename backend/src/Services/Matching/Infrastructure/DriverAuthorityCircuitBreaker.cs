namespace Matching.Infrastructure;

/// <summary>
/// B-W12-04: bounded, process-local backpressure for the authenticated Driver
/// authority. It is compatible with same-identity semantics because its only
/// effect is to fail fast: an open circuit returns DependencyUnavailable, which
/// the durable attempt ledger records as UNKNOWN — never as reservation
/// success, never as a rejection, and never with a fresh ReservationId.
///
/// Business denials (4xx/200 with a typed outcome) do not open the circuit. Only
/// transport failures, timeouts, malformed replies and 5xx/401/403 responses
/// count. A single half-open probe decides whether the dependency recovered.
/// </summary>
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
    private bool _probeInFlight;

    public DriverAuthorityCircuitBreaker(TimeProvider? clock = null,
        int failureThreshold = DefaultFailureThreshold, TimeSpan? openDuration = null)
    {
        if (failureThreshold < 1)
            throw new ArgumentOutOfRangeException(nameof(failureThreshold));
        _clock = clock ?? TimeProvider.System;
        _failureThreshold = failureThreshold;
        _openDuration = openDuration ?? DefaultOpenDuration;
        if (_openDuration <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(openDuration));
    }

    /// <summary>
    /// Returns false when the caller must fail fast. "circuit-open" means the
    /// cooldown has not elapsed; "circuit-half-open-busy" means another probe
    /// owns the single recovery slot.
    /// </summary>
    public bool TryEnter(out string reason)
    {
        lock (_gate)
        {
            var now = _clock.GetUtcNow();
            if (_openUntil is { } until && now < until)
            {
                reason = "circuit-open";
                return false;
            }

            if (_openUntil is not null)
            {
                if (_probeInFlight)
                {
                    reason = "circuit-half-open-busy";
                    return false;
                }

                _probeInFlight = true;
                reason = "half-open-probe";
                return true;
            }

            reason = "closed";
            return true;
        }
    }

    public void RecordSuccess()
    {
        lock (_gate)
        {
            _consecutiveFailures = 0;
            _openUntil = null;
            _probeInFlight = false;
        }
    }

    /// <summary>
    /// Releases a half-open probe without judging the dependency. Caller
    /// cancellation is not an authority failure.
    /// </summary>
    public void RecordCanceled()
    {
        lock (_gate)
            _probeInFlight = false;
    }

    public void RecordFailure()
    {
        lock (_gate)
        {
            var now = _clock.GetUtcNow();
            if (_openUntil is not null || _probeInFlight)
            {
                // A failed probe (or a failure while open) restarts the cooldown.
                _openUntil = now + _openDuration;
                _probeInFlight = false;
                return;
            }

            _consecutiveFailures++;
            if (_consecutiveFailures < _failureThreshold) return;
            _consecutiveFailures = 0;
            _openUntil = now + _openDuration;
        }
    }

    public bool IsOpen
    {
        get
        {
            lock (_gate)
                return _openUntil is { } until && _clock.GetUtcNow() < until;
        }
    }
}
