using Trip.Application;

namespace Trip.Infrastructure.Persistence;

// One attempt to pay a Ride through the internal mock PSP. The row is the
// checkout identity; the Trip row remains the money truth (online_paid_at).
// A trip has at most one PENDING session at a time (partial unique index);
// historical CANCELLED/EXPIRED/PAID rows are retained as demo evidence.
public sealed class SandboxPaymentSession
{
    public Guid SessionId { get; private set; }

    public Guid TripId { get; private set; }

    public string RiderId { get; private set; } = string.Empty;

    public long AmountMinor { get; private set; }

    public string Currency { get; private set; } = string.Empty;

    public string Status { get; private set; } = SandboxPaymentStatus.Pending;

    public DateTime CreatedAt { get; private set; }

    public DateTime ExpiresAt { get; private set; }

    public DateTime? PaidAt { get; private set; }

    private SandboxPaymentSession()
    {
    }

    internal static SandboxPaymentSession Create(
        Guid sessionId,
        Guid tripId,
        string riderId,
        long amountMinor,
        string currency,
        DateTime nowUtc,
        TimeSpan lifetime)
    {
        if (sessionId == Guid.Empty)
            throw new ArgumentException("Session id must not be empty.", nameof(sessionId));
        if (tripId == Guid.Empty)
            throw new ArgumentException("Trip id must not be empty.", nameof(tripId));
        ArgumentException.ThrowIfNullOrWhiteSpace(riderId);
        if (amountMinor < 0)
            throw new ArgumentOutOfRangeException(nameof(amountMinor));
        ArgumentException.ThrowIfNullOrWhiteSpace(currency);
        if (currency.Length > 3)
            throw new ArgumentException("Currency code must be at most 3 characters.", nameof(currency));
        if (lifetime <= TimeSpan.Zero)
            throw new ArgumentOutOfRangeException(nameof(lifetime));

        var now = SandboxPaymentPolicy.TruncateToMicrosecond(
            DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc));

        return new SandboxPaymentSession
        {
            SessionId = sessionId,
            TripId = tripId,
            RiderId = riderId,
            AmountMinor = amountMinor,
            Currency = currency,
            Status = SandboxPaymentStatus.Pending,
            CreatedAt = now,
            ExpiresAt = now.Add(lifetime),
        };
    }

    // Lazily persist the closed state when the checkout/webhook is read after
    // expiry. No background sweeper is introduced for the demo.
    internal bool ExpireIfNeeded(DateTime nowUtc)
    {
        if (!string.Equals(Status, SandboxPaymentStatus.Pending, StringComparison.Ordinal))
            return false;

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        if (now < ExpiresAt) return false;

        Status = SandboxPaymentStatus.Expired;
        return true;
    }

    // First PAID wins; a paid session is never rewritten by a replay.
    internal bool MarkPaid(DateTime nowUtc)
    {
        if (string.Equals(Status, SandboxPaymentStatus.Paid, StringComparison.Ordinal))
            return false;
        if (!string.Equals(Status, SandboxPaymentStatus.Pending, StringComparison.Ordinal))
            return false;

        var now = DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc);
        if (now >= ExpiresAt)
        {
            Status = SandboxPaymentStatus.Expired;
            return false;
        }

        Status = SandboxPaymentStatus.Paid;
        PaidAt = SandboxPaymentPolicy.TruncateToMicrosecond(now);
        return true;
    }

    // Cancellation is not a payment and is allowed without a signature. It
    // never downgrades a PAID session.
    internal bool MarkCancelled()
    {
        if (string.Equals(Status, SandboxPaymentStatus.Paid, StringComparison.Ordinal))
            return false;
        if (string.Equals(Status, SandboxPaymentStatus.Cancelled, StringComparison.Ordinal))
            return true;
        if (!string.Equals(Status, SandboxPaymentStatus.Pending, StringComparison.Ordinal))
            return false;

        Status = SandboxPaymentStatus.Cancelled;
        return true;
    }
}
