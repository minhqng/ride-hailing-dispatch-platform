namespace Trip.Infrastructure.Persistence;

// An obligation, never evidence that Driver release or Payment void succeeded.
// Identity is the original reservation/authorization, retained across redelivery.
public sealed class TripCleanupIntent
{
    public Guid TripId { get; set; }
    public string Kind { get; set; } = "";
    public string Identity { get; set; } = "";
    public string? DriverId { get; set; }
    public int MatchingRound { get; set; }
    public DateTime? ConfirmedAt { get; set; }
    public DateTime CreatedAt { get; set; }
}
