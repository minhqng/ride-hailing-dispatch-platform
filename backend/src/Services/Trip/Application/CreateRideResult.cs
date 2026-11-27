using Trip.Domain;

namespace Trip.Application;

// Narrow Slice-2 outcome vocabulary for CreateRide. No enterprise Result
// framework: the API boundary maps these to stable HTTP/error semantics.
public enum CreateRideStatus
{
    Created,
    Replay,
    ValidationFailure,
    IdempotencyConflict,
    ActiveTripConflict,
    QuoteRejected,
    PricingRejected,
    PricingUnavailable,
    InfrastructureFailure,
}

public sealed record CreateRideResult(
    CreateRideStatus Status,
    Domain.Trip? Trip,
    Guid? ConflictingTripId,
    string? ValidationMessage)
{
    // Stable machine code for QuoteRejected (QUOTE_INVALID/QUOTE_EXPIRED).
    public string? ErrorCode { get; init; }

    public static CreateRideResult Created(Domain.Trip trip) =>
        new(CreateRideStatus.Created, trip, null, null);

    public static CreateRideResult Replay(Domain.Trip trip) =>
        new(CreateRideStatus.Replay, trip, null, null);

    public static CreateRideResult Invalid(string message) =>
        new(CreateRideStatus.ValidationFailure, null, null, message);

    public static CreateRideResult Conflict(Guid existingTripId) =>
        new(CreateRideStatus.IdempotencyConflict, null, existingTripId, null);

    public static CreateRideResult ActiveConflict(Guid activeTripId) =>
        new(CreateRideStatus.ActiveTripConflict, null, activeTripId, null);

    public static CreateRideResult QuoteRejected(string code, string message) =>
        new(CreateRideStatus.QuoteRejected, null, null, message) { ErrorCode = code };

    public static CreateRideResult PricingRejected(string code, string message) =>
        new(CreateRideStatus.PricingRejected, null, null, message) { ErrorCode = code };

    public static CreateRideResult PricingUnavailable(string code) =>
        new(CreateRideStatus.PricingUnavailable, null, null,
            "A route could not be calculated; retry the request.") { ErrorCode = code };

    public static CreateRideResult Failure() =>
        new(CreateRideStatus.InfrastructureFailure, null, null, null);
}

// Validates the opaque client Idempotency-Key mechanically: present,
// non-empty, bounded length (1..128), visible ASCII only (0x21..0x7E).
// No business meaning is parsed from the key, and no replacement key is
// generated server-side during retry.
public static class IdempotencyKeyValidator
{
    public const int MaxLength = 128;

    public static bool TryValidate(string? key, out string normalized, out string? error)
    {
        normalized = string.Empty;
        error = null;

        if (string.IsNullOrWhiteSpace(key))
        {
            error = "Idempotency-Key header is required.";
            return false;
        }

        var trimmed = key.Trim();
        if (trimmed.Length is < 1 or > MaxLength)
        {
            error = $"Idempotency-Key must be 1..{MaxLength} characters.";
            return false;
        }

        foreach (var c in trimmed)
        {
            if (c is < (char)0x21 or > (char)0x7E)
            {
                error = "Idempotency-Key must contain only visible ASCII characters.";
                return false;
            }
        }

        normalized = trimmed;
        return true;
    }
}
