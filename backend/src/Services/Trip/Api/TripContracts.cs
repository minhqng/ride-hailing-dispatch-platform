using Trip.Domain;
using System.Text.Json.Serialization;

namespace Trip.Api;

// Snapshot-first API: Android consumes canonical resource snapshots, never
// TripRecord/EF entities/database column models. W05 exposes the current
// assignment reference (assignedDriverId, reservationId) plus the Trip-side
// payment authorization flag so Rider/Matching clients can render the current
// lifecycle without inferring authority. Null assignment means no current
// assignment; later slices add rescue/pickup/saga summaries (absent, not fake).
public sealed record GeoDto(double Latitude, double Longitude);

public sealed record FareDto(long AmountMinor, string Currency, string PriceVersion, DateTime FrozenAt);

public sealed record TripSnapshotDto(
    Guid TripId,
    string State,
    long StatusVersion,
    GeoDto Pickup,
    GeoDto Dropoff,
    FareDto Fare,
    int MatchingRound,
    string? AssignedDriverId,
    Guid? ReservationId,
    bool IsPaymentAuthorized,
    DateTime CreatedAt,
    DateTime LastUpdatedAt,
    string? MatchingStage = null, string? MatchingStatus = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? PaymentStatus = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? DriverSynchronizationStatus = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? CancellationReason = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] Guid? PickupChallengeId = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] string? PickupVerificationState = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateTime? PickupPinExpiresAt = null,
    string ServiceTier = Trip.Domain.TripServiceTier.Default,
    string PaymentMethod = Trip.Domain.TripPaymentMethod.Default,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateTime? ArrivedAt = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateTime? CompletedAt = null)
{
    public static TripSnapshotDto FromDomain(Domain.Trip trip) => new(
        trip.TripId,
        TripStateRules.ToCanonicalName(trip.State),
        trip.Version,
        new GeoDto(trip.Pickup.Latitude, trip.Pickup.Longitude),
        new GeoDto(trip.Dropoff.Latitude, trip.Dropoff.Longitude),
        new FareDto(trip.Fare.AmountMinor, trip.Fare.Currency, trip.Fare.PriceVersion, trip.Fare.FrozenAt),
        trip.MatchingRound,
        trip.AssignedDriverId,
        trip.ReservationId,
        trip.IsPaymentAuthorized,
        trip.CreatedAt,
        trip.UpdatedAt, trip.MatchingStage, trip.MatchingStatus,
        CancellationReason: trip.CancellationReason,
        PickupChallengeId: trip.CurrentPickupChallengeId,
        ServiceTier: trip.ServiceTier,
        PaymentMethod: trip.PaymentMethod,
        ArrivedAt: trip.ArrivedAt,
        CompletedAt: trip.CompletedAt);
}

public sealed record CreateRideBody(
    GeoDto? Pickup,
    GeoDto? Dropoff,
    string? ServiceTier = null,
    string? PaymentMethod = null,
    Guid? QuoteId = null);

// Stable error envelope: code drives client behavior, message is
// human-readable only. No constraint names, SQL, connection strings, stack
// traces or internal paths are ever returned.
public sealed record ErrorEnvelope(
    string Code,
    string Message,
    string RetryDirective,
    Guid? ResourceId,
    string? CorrelationId);

public static class RetryDirectives
{
    public const string DoNotRetry = "DO_NOT_RETRY";
    public const string RetrySameCommand = "RETRY_SAME_COMMAND";
    public const string ReconcileExisting = "RECONCILE_EXISTING";
    public const string RefreshResource = "REFRESH_RESOURCE";
    public const string ReauthOrUserAction = "REAUTH_OR_USER_ACTION";
    public const string ShowTerminalResult = "SHOW_TERMINAL_RESULT";
}

public static class ErrorCodes
{
    public const string ValidationFailed = "VALIDATION_FAILED";
    public const string Unauthenticated = "UNAUTHENTICATED";
    public const string Forbidden = "FORBIDDEN";
    public const string IdempotencyConflict = "IDEMPOTENCY_CONFLICT";
    public const string ActiveTripConflict = "ACTIVE_TRIP_CONFLICT";
    public const string ActiveTripNotFound = "ACTIVE_TRIP_NOT_FOUND";
    public const string RescueConflict = "RESCUE_CONFLICT";
    public const string RescueLimitReached = "RESCUE_LIMIT_REACHED";
    public const string RescueUnknown = "RESCUE_UNKNOWN";
    public const string QuoteInvalid = "QUOTE_INVALID";
    public const string QuoteExpired = "QUOTE_EXPIRED";
    public const string InfrastructureError = "INFRASTRUCTURE_ERROR";
}
