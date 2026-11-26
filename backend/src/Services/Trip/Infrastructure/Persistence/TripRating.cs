namespace Trip.Infrastructure.Persistence;

// One Rider rating per completed Trip. The Trip is the identity, so a retry
// can only replay the same rating; a different rating for the same Trip is a
// conflict rather than an overwrite. Tip is a Trip-side recorded amount, not a
// Payment capture instruction (no cross-service write from this row).
public sealed class TripRating
{
    public Guid TripId { get; private set; }

    public string RiderId { get; private set; } = string.Empty;

    public string DriverId { get; private set; } = string.Empty;

    public int Stars { get; private set; }

    public long TipMinor { get; private set; }

    public DateTime CreatedAt { get; private set; }

    private TripRating()
    {
    }

    internal static TripRating Create(
        Guid tripId, string riderId, string driverId, int stars, long tipMinor, DateTime createdAtUtc)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);
        if (stars is < 1 or > 5) throw new ArgumentOutOfRangeException(nameof(stars));
        if (tipMinor < 0) throw new ArgumentOutOfRangeException(nameof(tipMinor));

        return new TripRating
        {
            TripId = tripId,
            RiderId = riderId,
            DriverId = driverId,
            Stars = stars,
            TipMinor = tipMinor,
            CreatedAt = DateTime.SpecifyKind(createdAtUtc, DateTimeKind.Utc),
        };
    }
}
