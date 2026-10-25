namespace Trip.Infrastructure.Persistence;

// Workflow state is separate from the physical Trip state. A timed-out effect
// stays unknown and keeps its original identity, including after process death.
public sealed class TripSaga
{
    public Guid SagaId { get; set; }
    public Guid TripId { get; set; }
    public string CurrentStep { get; set; } = "PAYMENT_AUTH_PENDING";
    public string Status { get; set; } = "PENDING";
    public long StepVersion { get; set; } = 1;
    public string? PendingOperationKey { get; set; }
    public DateTime? DeadlineAt { get; set; }
    public string? FailureCode { get; set; }
    public DateTime CreatedAt { get; set; }
    public DateTime UpdatedAt { get; set; }
    public string AuthorizationKey { get; set; } = "";
    public string? CaptureKey { get; set; }
    public string? VoidKey { get; set; }
    public Guid? AuthorizationOperationId { get; set; }
    public Guid? CaptureOperationId { get; set; }
    public Guid? VoidOperationId { get; set; }
    public string DriverId { get; set; } = "";
    public Guid ReservationId { get; set; }
    public int MatchingRound { get; set; }
    public bool CancelRequested { get; set; }
    // Ride Rescue compensation is deliberately separate from Rider cancellation:
    // the same Trip continues in a newer round, so this Saga must release/void
    // the superseded assignment without cancelling the physical Trip.
    public bool RescueRequested { get; set; }
    public bool AuthorizationResolved { get; set; }
    public bool AuthorizationSucceeded { get; set; }
    public bool CaptureResolved { get; set; }

    public void Move(string step, string status, string? pending, DateTime now, string? failure = null)
    {
        if (CurrentStep == step && Status == status && PendingOperationKey == pending && FailureCode == failure) return;
        CurrentStep = step; Status = status; PendingOperationKey = pending;
        DeadlineAt = status is "PENDING" or "COMPENSATING" ? now.AddMinutes(2) : null;
        FailureCode = failure; StepVersion++; UpdatedAt = now;
    }
}
