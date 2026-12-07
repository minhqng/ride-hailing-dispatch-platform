namespace Trip.Infrastructure.Persistence;

// One durable attestation per completed cash trip. A unique operation ID
// lets a client retry safely and prevents reuse on another trip.
public sealed class TripCashCollection
{
    public Guid TripId { get; private set; }

    public Guid OperationId { get; private set; }

    public Guid ReservationId { get; private set; }

    public int MatchingRound { get; private set; }

    public string DriverId { get; private set; } = string.Empty;

    public long CollectedAmountMinor { get; private set; }

    public string Currency { get; private set; } = string.Empty;

    public DateTime CollectedAt { get; private set; }

    public DateTime CreatedAt { get; private set; }

    private TripCashCollection()
    {
    }

    internal static TripCashCollection Create(
        Guid tripId,
        Guid operationId,
        Guid reservationId,
        int matchingRound,
        string driverId,
        long collectedAmountMinor,
        string currency,
        DateTime nowUtc)
    {
        if (operationId == Guid.Empty)
            throw new ArgumentException("OperationId must not be empty.", nameof(operationId));
        if (reservationId == Guid.Empty)
            throw new ArgumentException("ReservationId must not be empty.", nameof(reservationId));
        if (matchingRound < 0)
            throw new ArgumentOutOfRangeException(nameof(matchingRound));
        ArgumentException.ThrowIfNullOrWhiteSpace(driverId);
        if (collectedAmountMinor < 0)
            throw new ArgumentOutOfRangeException(nameof(collectedAmountMinor));
        ArgumentException.ThrowIfNullOrWhiteSpace(currency);
        if (currency.Length > 8)
            throw new ArgumentException("Currency code must be at most 8 characters.", nameof(currency));

        // PostgreSQL stores microseconds. Return the same timestamp on apply and replay.
        var ticks = nowUtc.Ticks - nowUtc.Ticks % TimeSpan.TicksPerMicrosecond;
        var now = new DateTime(ticks, DateTimeKind.Utc);
        return new TripCashCollection
        {
            TripId = tripId,
            OperationId = operationId,
            ReservationId = reservationId,
            MatchingRound = matchingRound,
            DriverId = driverId,
            CollectedAmountMinor = collectedAmountMinor,
            Currency = currency,
            CollectedAt = now,
            CreatedAt = now,
        };
    }
}
