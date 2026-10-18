using System.Text.Json;
using Trip.Domain;
using Xunit;

namespace Trip.Tests.Integration;

// A-W05-04 cross-service seam compatibility (docs/01 §1.4; docs/05A §9 A-W05-06).
//
// These are CONTRACT FIXTURE tests, not live cross-service E2E: B/C W05
// implementations are not on main, so no real Matching/Payment service is
// called. Each fixture mirrors the already-frozen shapes observed read-only:
//   B-W05 shadow: Matching attempt ledger (tripId, matchingRound, driverId
//     string, reservationId Guid, READY) — Trip must accept exactly that
//     fencing context and reject stale/different identities.
//   C Payment: operationKey string + trusted authorize result — Trip records
//     the trusted result without inventing Payment truth.
// A disposable combined candidate is NOT merged; these fixtures only prove
// Trip-side shape compatibility for the later team integration review.
public sealed class TripCrossServiceContractTests
{
    private static readonly DateTime T0 = new(2026, 10, 1, 8, 0, 0, DateTimeKind.Utc);

    private static Trip.Domain.Trip NewTrip() =>
        Trip.Domain.Trip.Create(
            Guid.NewGuid(), "rider-x-bc",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);

    [Fact]
    public void MatchingAttemptLedgerShape_IsCompatibleWithTripFencingContext()
    {
        // Mirrors B-W05 MatchingAttemptRecord fields (read-only reference):
        // TripId Guid, MatchingRound int, DriverId string, ReservationId Guid.
        var ledgerJson = """
            {
              "tripId": "11111111-1111-1111-1111-111111111111",
              "matchingRound": 0,
              "ordinal": 0,
              "driverId": "driver-b-ledger-01",
              "reservationId": "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa",
              "observedDriverVersion": 3,
              "status": "READY"
            }
            """;
        using var doc = JsonDocument.Parse(ledgerJson);
        var root = doc.RootElement;

        var tripId = Guid.Parse(root.GetProperty("tripId").GetString()!);
        var round = root.GetProperty("matchingRound").GetInt32();
        var driverId = root.GetProperty("driverId").GetString()!;
        var reservationId = Guid.Parse(root.GetProperty("reservationId").GetString()!);

        // Trip consumes exactly this context for reservation + acceptance.
        var trip = Trip.Domain.Trip.Create(
            tripId, "rider-x-bc",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);

        Assert.True(trip.RecordDriverReservation(driverId, reservationId, round, T0.AddMinutes(1)));
        Assert.Equal(driverId, trip.AssignedDriverId);
        Assert.Equal(reservationId, trip.ReservationId);
        Assert.Equal(round, trip.MatchingRound);

        Assert.True(trip.RecordDriverAccepted(driverId, reservationId, round, T0.AddMinutes(2)));
        Assert.Equal(TripState.DriverAccepted, trip.State);
    }

    [Fact]
    public void DriverReservedV1Concept_RequiresMatchingRound_TripEnforcesIt()
    {
        // Agreed ownership (task §8): DriverReservedV1 is issued by the
        // authoritative Driver Service Outbox and must carry matchingRound.
        // Trip never trusts Matching to invent reservation success; it records
        // the authoritative outcome only when the round matches current.
        var trip = NewTrip();

        var currentRound = trip.MatchingRound;
        var driverId = "driver-reserved-v1";
        var reservationId = Guid.NewGuid();

        // Current round: accepted.
        Assert.True(trip.RecordDriverReservation(driverId, reservationId, currentRound, T0.AddMinutes(1)));

        // Stale round evidence (round + 1 fabricated, or old round after
        // advance) cannot overwrite: here a future round is stale because the
        // Trip is still in round 0.
        Assert.Throws<InvalidOperationException>(() =>
            trip.RecordDriverAccepted(driverId, reservationId, currentRound + 1, T0.AddMinutes(2)));
        Assert.Equal(TripState.DriverReserved, trip.State);
    }

    [Fact]
    public void MatchingFailedV1Concept_OnlyFromMatchingWithoutAssignment()
    {
        // Agreed ownership: MatchingFailedV1 is issued by the MatchingRound
        // Outbox with matchingRound. Trip accepts it only from MATCHING with
        // no assignment; after reservation it is rejected (no regression).
        var fresh = NewTrip();
        Assert.True(fresh.MarkMatchingFailed(T0.AddMinutes(1)));
        Assert.Equal(TripState.MatchFailed, fresh.State);

        var reserved = NewTrip();
        reserved.RecordDriverReservation("d1", Guid.NewGuid(), 0, T0.AddMinutes(1));
        Assert.Throws<InvalidOperationException>(() => reserved.MarkMatchingFailed(T0.AddMinutes(2)));
    }

    [Fact]
    public void PaymentAuthorizeConcept_OperationKeyShape_Compatible()
    {
        // Mirrors C Payment OperationKey: non-empty string (<=128), reused for
        // the same logical effect. Trip stores the trusted key without
        // implementing Payment transitions.
        var trip = NewTrip();
        var driverId = "driver-pay-01";
        var reservationId = Guid.NewGuid();
        const string operationKey = "pay-op-compat-001";

        trip.RecordDriverReservation(driverId, reservationId, 0, T0.AddMinutes(1));
        trip.RecordDriverAccepted(driverId, reservationId, 0, T0.AddMinutes(2));

        Assert.True(trip.MarkPaymentAuthorized(driverId, reservationId, 0, operationKey, T0.AddMinutes(3)));
        Assert.True(trip.IsPaymentAuthorized);
        Assert.Equal(operationKey, trip.PaymentOperationKey);

        // Same logical effect replay: same key is safe no-op.
        Assert.False(trip.MarkPaymentAuthorized(driverId, reservationId, 0, operationKey, T0.AddMinutes(4)));
    }

    [Fact]
    public void CorrelationPropagation_TripIdStableAcrossSeam()
    {
        // The same tripId travels end-to-end (Create -> Matching round ->
        // assignment -> snapshot). A new matching stage or rescue round is
        // never a new Trip (docs/00 §5.1).
        var tripId = Guid.NewGuid();
        var trip = Trip.Domain.Trip.Create(
            tripId, "rider-corr",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(185000, "VND", "v1", T0), T0);

        var driverId = "driver-corr-01";
        var reservationId = Guid.NewGuid();
        trip.RecordDriverReservation(driverId, reservationId, 0, T0.AddMinutes(1));

        Assert.Equal(tripId, trip.TripId);
        Assert.Equal(0, trip.MatchingRound);
        Assert.Equal(driverId, trip.AssignedDriverId);
    }
}
