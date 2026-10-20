namespace Trip.Infrastructure.Execution;

// Authority contracts for the cancellation cleanup executor . Trip never mutates Driver or Payment databases directly; it calls
// each owning service through these seams. Verdict language mirrors the
// owning services' own outcome taxonomy (Driver ReleaseDriverOutcome,
// Payment ReconcileAsync) so UNKNOWN stays UNKNOWN and success is never
// invented when evidence is missing.

/// <summary>Authored by Trip; enforces the recovery fence on the Driver side.</summary>
public sealed record DriverReleaseInvocation(string DriverId, Guid TripId, Guid ReservationId);

/// <summary>
/// Settlement of one Driver release attempt. Released and
/// ReplayAlreadyReleased are authoritative terminal confirmations; an
/// Unknown outcome must be retried with the SAME identity, never re-keyed.
/// </summary>
public abstract record DriverReleaseVerdict
{
    public sealed record Released : DriverReleaseVerdict;
    public sealed record ReplayAlreadyReleased : DriverReleaseVerdict;
    public sealed record StaleReservationConflict(string Reason) : DriverReleaseVerdict;
    public sealed record NotFound : DriverReleaseVerdict;
    public sealed record NotApplicable(string Reason) : DriverReleaseVerdict;
    public sealed record ValidationFailure(string Reason) : DriverReleaseVerdict;

    /// <summary>The Driver commit result could not be observed; effect is UNKNOWN.</summary>
    public sealed record Unknown(string Reason) : DriverReleaseVerdict;
}

/// <summary>Authored by Trip for its own authorization operation key.</summary>
public sealed record PaymentVoidInvocation(
    string AuthorizationOperationKey, Guid TripId, long AmountMinor, string Currency);

/// <summary>
/// Settlement of one Payment void attempt. Only an authoritative VOIDED
/// outcome completes the obligation; provider review states and lost
/// responses stay unpublished and are retried with the same operation key.
/// </summary>
public abstract record PaymentVoidVerdict
{
    public sealed record Voided : PaymentVoidVerdict;
    public sealed record PermanentFailure(string Reason) : PaymentVoidVerdict;
    public sealed record TransientFailure(string Reason) : PaymentVoidVerdict;

    /// <summary>Provider outcome unconfirmed; retry re-dispatches the same key.</summary>
    public sealed record Unknown(string Reason) : PaymentVoidVerdict;
}

public interface IDriverReleaseAuthority
{
    Task<DriverReleaseVerdict> ReleaseAsync(DriverReleaseInvocation invocation, CancellationToken cancellationToken);
}

public interface IPaymentVoidAuthority
{
    Task<PaymentVoidVerdict> VoidAsync(PaymentVoidInvocation invocation, CancellationToken cancellationToken);
}

/// <summary>One executor poll cycle, for tests and operational drain pumps.</summary>
public sealed record TripCleanupDrainSummary(int Claimed, int Completed, int PermanentFailures, int Retried);
