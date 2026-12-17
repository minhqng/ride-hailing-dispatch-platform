using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace Trip.Application;

// Options for the internal mock PSP. The surface is default-deny: without
// Payment:Sandbox:Enabled the ride endpoints answer SANDBOX_DISABLED and the
// anonymous checkout/webhook pages are not served.
public sealed class SandboxPaymentOptions
{
    public const string SectionName = "Payment:Sandbox";

    public bool Enabled { get; set; }

    // Shared HMAC secret. Generated locally for the demo (never a real PSP).
    // Required when Enabled is true; an empty secret fails startup.
    public string Secret { get; set; } = string.Empty;

    // Absolute external base (e.g. the Cloudflare tunnel). When empty the
    // incoming request scheme+host is used, which keeps tests/dev self-contained.
    public string PublicBaseUrl { get; set; } = string.Empty;
}

public static class SandboxPaymentStatus
{
    public const string Pending = "PENDING";
    public const string Paid = "PAID";
    public const string Cancelled = "CANCELLED";
    public const string Expired = "EXPIRED";
    public const string None = "NONE";
}

public enum SandboxStartDecision
{
    Disabled,
    NotFound,
    PaymentNotApplicable,
    Start,
}

// Server-side rules for the mock PSP, shared by endpoints, persistence and
// tests. This is deliberately not a Payment service: it is a Trip-owned demo
// surface whose only money fact is the online_paid_at column on the Trip.
public static class SandboxPaymentPolicy
{
    public const string OnlinePaid = "ONLINE_PAID";
    public const string PaymentNotApplicable = "PAYMENT_NOT_APPLICABLE";

    public static TimeSpan SessionLifetime => TimeSpan.FromMinutes(15);

    public static TimeSpan SignatureMaxAge => TimeSpan.FromMinutes(5);

    // A Durable payment status is never overwritten by a later session; the
    // online-paid fact has precedence over every cash state.
    public static string ResolvePaymentStatus(DateTime? onlinePaidAt, DateTime? cashCollectedAt) =>
        onlinePaidAt is not null
            ? OnlinePaid
            : CashCollectionConfirmation.CashPaymentStatus(cashCollectedAt);

    public static SandboxStartDecision DecideStart(
        bool enabled, bool tripExists, bool ownedByCaller, string? tripState)
    {
        if (!enabled) return SandboxStartDecision.Disabled;
        if (!tripExists || !ownedByCaller) return SandboxStartDecision.NotFound;
        if (!IsPayableState(tripState))
            return SandboxStartDecision.PaymentNotApplicable;
        return SandboxStartDecision.Start;
    }

    public static bool IsPayableState(string? state) => state is "IN_PROGRESS" or "COMPLETED";

    // Read-side truth for a session whose EXPIRED transition may not have been
    // persisted yet (the sweeper is intentionally absent in the demo).
    public static string EffectiveStatus(string status, DateTime expiresAtUtc, DateTime nowUtc) =>
        string.Equals(status, SandboxPaymentStatus.Pending, StringComparison.Ordinal) &&
        nowUtc >= DateTime.SpecifyKind(expiresAtUtc, DateTimeKind.Utc)
            ? SandboxPaymentStatus.Expired
            : status;

    public static DateTime TruncateToMicrosecond(DateTime value)
    {
        var ticks = value.Ticks - value.Ticks % TimeSpan.TicksPerMicrosecond;
        return new DateTime(ticks, DateTimeKind.Utc);
    }

    // ISO-8601 instant used inside the signed payload and the checkout form.
    public static string FormatIssuedAt(DateTime nowUtc) =>
        DateTime.SpecifyKind(nowUtc, DateTimeKind.Utc)
            .ToString("O", CultureInfo.InvariantCulture);
}

// HMACSHA256(secret, sessionId + "|" + outcome + "|" + issuedAt), hex encoded.
// Both the checkout page renderer and the webhook verifier use this class, so a
// valid page signature is the only way a form can request a state change.
public static class SandboxPaymentSignature
{
    public static string Payload(Guid sessionId, string outcome, string issuedAt) =>
        $"{sessionId:D}|{outcome}|{issuedAt}";

    public static string Sign(string secret, Guid sessionId, string outcome, string issuedAt)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(secret);
        var hash = HMACSHA256.HashData(
            Encoding.UTF8.GetBytes(secret),
            Encoding.UTF8.GetBytes(Payload(sessionId, outcome, issuedAt)));
        return Convert.ToHexString(hash).ToLowerInvariant();
    }

    // Constant-time verification. Malformed signatures fail closed.
    public static bool Verify(
        string secret, Guid sessionId, string outcome, string issuedAt, string? signature)
    {
        if (string.IsNullOrWhiteSpace(secret) || string.IsNullOrWhiteSpace(signature))
            return false;

        byte[] provided;
        try
        {
            provided = Convert.FromHexString(signature);
        }
        catch (FormatException)
        {
            return false;
        }

        var expected = HMACSHA256.HashData(
            Encoding.UTF8.GetBytes(secret),
            Encoding.UTF8.GetBytes(Payload(sessionId, outcome, issuedAt)));
        return provided.Length == expected.Length &&
            CryptographicOperations.FixedTimeEquals(provided, expected);
    }
}
