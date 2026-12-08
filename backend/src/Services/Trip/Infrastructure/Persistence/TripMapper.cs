using Trip.Domain;

namespace Trip.Infrastructure.Persistence;

// Explicit domain <-> persistence translation. The aggregate never knows how
// EF stores it; TripRecord never validates transitions. Mapping preserves
// every authoritative fact (including W05 assignment/payment reference) and
// never derives a new fare, resets or increments Version.
internal static class TripMapper
{
    public static TripRecord ToRecord(Domain.Trip trip) =>
        TripRecord.CreateAuthoritative(
            trip.TripId,
            trip.RiderId,
            TripStateRules.ToCanonicalName(trip.State),
            trip.MatchingRound,
            trip.Version,
            trip.Pickup.Latitude,
            trip.Pickup.Longitude,
            trip.Dropoff.Latitude,
            trip.Dropoff.Longitude,
            trip.Fare,
            trip.CreatedAt,
            trip.UpdatedAt,
            trip.AssignedDriverId,
            trip.ReservationId,
            trip.IsPaymentAuthorized,
            trip.PaymentOperationKey, trip.MatchingStage, trip.MatchingStatus, trip.MatchingProgressVersion,
            trip.RescueCount, trip.PickupContextRevokedAt, trip.CancellationReason,
            trip.CurrentPickupChallengeId, trip.ServiceTier, trip.PaymentMethod,
            trip.ArrivedAt, trip.CompletedAt, RideStopsJson.Serialize(trip.Stops),
            trip.OnlinePaidAt, trip.OnlinePaymentSessionId);

    public static void ApplyToRecord(Domain.Trip trip, TripRecord record)
    {
        if (record.TripId != trip.TripId)
        {
            throw new InvalidOperationException("Cannot map a Trip onto a different Trip row.");
        }

        record.ApplyAuthoritySnapshot(
            TripStateRules.ToCanonicalName(trip.State),
            trip.MatchingRound,
            trip.Version,
            trip.Pickup.Latitude,
            trip.Pickup.Longitude,
            trip.Dropoff.Latitude,
            trip.Dropoff.Longitude,
            trip.Fare,
            trip.UpdatedAt,
            trip.AssignedDriverId,
            trip.ReservationId,
            trip.IsPaymentAuthorized,
            trip.PaymentOperationKey, trip.MatchingStage, trip.MatchingStatus, trip.MatchingProgressVersion,
            trip.RescueCount, trip.PickupContextRevokedAt, trip.CancellationReason,
            trip.CurrentPickupChallengeId, trip.ServiceTier, trip.PaymentMethod,
            trip.ArrivedAt, trip.CompletedAt, RideStopsJson.Serialize(trip.Stops),
            trip.OnlinePaidAt, trip.OnlinePaymentSessionId);
    }

    public static Domain.Trip ToDomain(TripRecord record)
    {
        if (record.PickupLatitude is not { } pickupLat
            || record.PickupLongitude is not { } pickupLon
            || record.DropoffLatitude is not { } dropoffLat
            || record.DropoffLongitude is not { } dropoffLon
            || record.FareAmountMinor is not { } fareAmount
            || record.FareCurrency is not { } fareCurrency
            || record.FarePriceVersion is not { } farePriceVersion
            || record.FareFrozenAt is not { } fareFrozenAt)
        {
            throw new TripDataException(
                record.TripId, "legacy W3 mechanical row without Slice-1 authority fields");
        }

        TripState state;
        try
        {
            state = TripStateRules.ParseCanonicalName(record.State);
        }
        catch (InvalidOperationException ex)
        {
            throw new TripDataException(record.TripId, $"unknown persisted state ({ex.Message})");
        }

        try
        {
            var fare = new FareSnapshot(fareAmount, fareCurrency, farePriceVersion, fareFrozenAt)
            {
                DistanceMeters = record.FareDistanceMeters ?? 0,
                DurationSeconds = record.FareDurationSeconds ?? 0,
                DistanceSource = record.FareDistanceSource ?? FareSnapshot.DistanceSourceLegacy,
                RouteHash = record.FareRouteHash,
                BaseMinor = record.FareBaseMinor ?? 0,
                DistanceMinor = record.FareDistanceMinor ?? 0,
                TimeMinor = record.FareTimeMinor ?? 0,
                BookingMinor = record.FareBookingMinor ?? 0,
                TollMinor = record.FareTollMinor ?? 0,
                ParkingMinor = record.FareParkingMinor ?? 0,
                WaitingMinor = record.FareWaitingMinor ?? 0,
                SubtotalMinor = record.FareSubtotalMinor ?? 0,
                MinFareAdjustmentMinor = record.FareMinFareAdjustmentMinor ?? 0,
                SurgeMinor = record.FareSurgeMinor ?? 0,
                SurgeBps = record.FareSurgeBps ?? 0,
                PromoCode = record.PromoCode,
                PromoDiscountMinor = record.FarePromoDiscountMinor ?? 0,
                MembershipTier = record.FareMembershipTier ?? FareSnapshot.MembershipTierBronze,
                MembershipDiscountMinor = record.FareMembershipDiscountMinor ?? 0,
                TaxMinor = record.FareTaxMinor ?? 0,
                TaxMode = record.FareTaxMode ?? FareSnapshot.TaxModeIncluded,
                CommissionMinor = record.FareCommissionMinor ?? 0,
                DriverNetMinor = record.FareDriverNetMinor ?? 0,
            };
            fare.ValidateBreakdown();
            var stops = RideStopsJson.Deserialize(record.Stops);

            return Domain.Trip.Rehydrate(
                record.TripId,
                record.RiderId,
                state,
                record.MatchingRound,
                record.Version,
                new GeoPoint(pickupLat, pickupLon),
                new GeoPoint(dropoffLat, dropoffLon),
                fare,
                record.CreatedAt,
                record.UpdatedAt,
                record.AssignedDriverId,
                record.ReservationId,
                record.IsPaymentAuthorized,
                record.PaymentOperationKey, record.MatchingStage, record.MatchingStatus, record.MatchingProgressVersion,
                record.RescueCount, record.PickupContextRevokedAt, record.CancellationReason,
                record.CurrentPickupChallengeId, record.ServiceTier, record.PaymentMethod,
                record.ArrivedAt, record.CompletedAt, stops,
                record.OnlinePaidAt, record.OnlinePaymentSessionId);
        }
        catch (Exception ex) when (ex is ArgumentException or ArgumentOutOfRangeException)
        {
            throw new TripDataException(record.TripId, $"corrupted persisted value ({ex.Message})");
        }
    }
}
