using Trip.Domain;
using System.Text.Json.Serialization;

namespace Trip.Api;

// Snapshot-first API: Android consumes canonical resource snapshots, never
// TripRecord/EF entities/database column models. The snapshot exposes the current
// assignment reference (assignedDriverId, reservationId) plus the Trip-side
// payment authorization flag so Rider/Matching clients can render the current
// lifecycle without inferring authority. Null assignment means no current
// assignment; rescue/pickup/saga summaries are omitted when absent, never faked.
public sealed record GeoDto(double Latitude, double Longitude);

public sealed record FareDto(long AmountMinor, string Currency, string PriceVersion, DateTime FrozenAt);

// Additive server-owned breakdown returned alongside every fare (quote,
// create/replay snapshot, receipt, earnings). Legacy p0-v1 rows are projected
// with base = frozen amount and distanceSource = LEGACY, never with invented
// components.
public sealed record PricingBreakdownDto(
    string PriceVersion,
    string Currency,
    long BaseMinor,
    long DistanceMinor,
    long TimeMinor,
    long BookingMinor,
    long TollMinor,
    long ParkingMinor,
    long WaitingMinor,
    long SubtotalMinor,
    long MinFareAdjustmentMinor,
    long SurgeMinor,
    double SurgeMultiplier,
    string? PromoCode,
    long PromoDiscountMinor,
    long TaxMinor,
    string TaxMode,
    long CommissionMinor,
    long DriverNetMinor,
    long TotalMinor,
    double DistanceMeters,
    double DurationSeconds,
    string DistanceSource,
    string MembershipTier,
    long MembershipDiscountMinor)
{
    public static PricingBreakdownDto From(FareSnapshot fare)
    {
        var view = fare.BreakdownView();
        return new PricingBreakdownDto(
            view.PriceVersion,
            view.Currency,
            view.BaseMinor,
            view.DistanceMinor,
            view.TimeMinor,
            view.BookingMinor,
            view.TollMinor,
            view.ParkingMinor,
            view.WaitingMinor,
            view.SubtotalMinor,
            view.MinFareAdjustmentMinor,
            view.SurgeMinor,
            (double)view.SurgeMultiplier,
            view.PromoCode,
            view.PromoDiscountMinor,
            view.TaxMinor,
            view.TaxMode,
            view.CommissionMinor,
            view.DriverNetMinor,
            view.TotalMinor,
            view.DistanceMeters,
            view.DurationSeconds,
            view.DistanceSource,
            view.MembershipTier,
            view.MembershipDiscountMinor);
    }
}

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
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] DateTime? CompletedAt = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] PricingBreakdownDto? Pricing = null,
    // Ordered intermediate stops. Always an array (empty when the ride has
    // none, including all legacy rows) so clients can draw the route without
    // a null check.
    IReadOnlyList<GeoDto>? Stops = null)
{
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public DriverCashCollectionEndpoints.CashCollectionFactDto? CashCollection { get; init; }

    // Cash-collected confirmation. Always present: false/null until the
    // assigned Driver confirms the completed CASH fare, then true with the
    // immutable first timestamp.
    public bool CashCollected { get; init; }

    public DateTime? CashCollectedAt { get; init; }

    // Sandbox online-payment fact. Additive next to the cash flags; a paid
    // online session is the highest-precedence payment state.
    public bool OnlinePaid { get; init; }

    public DateTime? OnlinePaidAt { get; init; }

    // The current round's capture outcome is unresolved (a payment-saga condition,
    // never a money-collected fact). Null means the producing read did not consult
    // the saga, so the property is omitted rather than reported as a false negative.
    // A CASH snapshot keeps its attestation-derived PaymentStatus and still carries
    // this flag when its saga needs review.
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public bool? ReviewRequired { get; init; }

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
        CompletedAt: trip.CompletedAt,
        Pricing: PricingBreakdownDto.From(trip.Fare),
        Stops: trip.Stops.Select(stop => new GeoDto(stop.Latitude, stop.Longitude)).ToArray())
    {
        OnlinePaid = trip.OnlinePaidAt is not null,
        OnlinePaidAt = trip.OnlinePaidAt,
    };
}

public sealed record CreateRideBody(
    GeoDto? Pickup,
    GeoDto? Dropoff,
    string? ServiceTier = null,
    string? PaymentMethod = null,
    Guid? QuoteId = null,
    string? PromoCode = null,
    List<GeoDto>? Stops = null);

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
    public const string TripNotCompleted = "TRIP_NOT_COMPLETED";
    public const string CashNotApplicable = "CASH_NOT_APPLICABLE";
    public const string RescueConflict = "RESCUE_CONFLICT";
    public const string RescueLimitReached = "RESCUE_LIMIT_REACHED";
    public const string RescueUnknown = "RESCUE_UNKNOWN";
    public const string QuoteInvalid = "QUOTE_INVALID";
    public const string QuoteExpired = "QUOTE_EXPIRED";
    public const string RouteUnavailable = "ROUTE_UNAVAILABLE";
    public const string PromoInvalid = "PROMO_INVALID";
    public const string ScheduledRideNotFound = "SCHEDULED_RIDE_NOT_FOUND";
    public const string ScheduledRideConflict = "SCHEDULED_RIDE_CONFLICT";
    public const string InfrastructureError = "INFRASTRUCTURE_ERROR";
}
