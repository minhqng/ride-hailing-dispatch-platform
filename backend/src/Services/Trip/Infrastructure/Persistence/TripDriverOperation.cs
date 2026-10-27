namespace Trip.Infrastructure.Persistence;

// Immutable downstream request; retries never re-read a version or rekey an effect.
public sealed class TripDriverOperation
{
    public Guid OperationId { get; set; }
    public Guid TripId { get; set; }
    public string DriverId { get; set; } = "";
    public Guid ReservationId { get; set; }
    public string Kind { get; set; } = "";
    public string CommandJson { get; set; } = "";
    public long ExpectedTripVersion { get; set; }
    public string Status { get; set; } = "PENDING";
    public int Attempts { get; set; }
    public DateTime NextAttemptAt { get; set; }
    public string? LastOutcome { get; set; }
    public DateTime CreatedAt { get; set; }
}
