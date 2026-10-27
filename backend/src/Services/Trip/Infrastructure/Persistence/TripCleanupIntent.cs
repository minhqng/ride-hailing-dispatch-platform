namespace Trip.Infrastructure.Persistence;

// Durable cleanup obligation written when a cancellation commits compensations.
// Identity is the original reservation/authorization, retained across redelivery.
public sealed class TripCleanupIntent
{
    public Guid TripId { get; set; }
    public string Kind { get; set; } = "";        // "ReleaseReservation" | "VoidAuthorization"
    public string Identity { get; set; } = "";    // reservationId "D" or paymentOperationKey
    public string? DriverId { get; set; }
    public int MatchingRound { get; set; }
    public DateTime? ConfirmedAt { get; set; }
    public DateTime CreatedAt { get; set; }

    // Execution columns . They belong to the cleanup
    // executor, never to the cancelling transaction, which only inserts rows.
    public TripCleanupExecutionState ExecutorState { get; set; } = TripCleanupExecutionState.Pending;
    public int AttemptCount { get; set; }
    public string? ClaimedBy { get; set; }
    public DateTime? ClaimExpiresUtc { get; set; }
    public DateTime? LastAttemptUtc { get; set; }
    public string? LastError { get; set; }        // bounded operator diagnostics; erases only on success
    public DateTime? CompletedUtc { get; set; }
}

/// <summary>
/// Durable execution lifecycle. Completed alone confirms the effect.
/// PermanentFailure and Exhausted retain obligations for operator review;
/// neither records successful completion or automatically retries.
/// </summary>
public enum TripCleanupExecutionState
{
    Pending = 0,
    Executing = 1,
    Completed = 2,
    RetryableFailure = 3,
    PermanentFailure = 4,
    Exhausted = 5
}
