extern alias PaymentSvc;

using PaymentSvc::Payment.Contracts;
using PaymentSvc::Payment.Domain;
using Trip.Api;
using Xunit;

namespace Trip.Tests.TrustClosure;

// C-W13-M02 / RHI-023.
//
// Physical COMPLETED is terminal. A capture that is still pending or requires
// review changes the receipt projection only; it must never roll the Trip back.
// The receipt statuses are the same values Android maps to PendingCapture /
// PendingReview, so a refresh displays "payment pending/review" while the ride
// remains completed.
public sealed class CaptureFailureReceiptTests
{
    private static PaymentOperation Capture(global::Trip.Domain.Trip trip, DateTimeOffset now, params PaymentProviderMode[] modes)
    {
        var operation = PaymentOperation.Create("capture-c-w13", trip.TripId, PaymentOperationType.Capture,
            185000, "VND", now, "auth-c-w13");
        operation.BeginAttempt(now);
        foreach (var mode in modes)
            operation.Execute(mode, now);
        return operation;
    }

    [Fact]
    public void Pending_capture_receipt_is_not_a_trip_rollback()
    {
        var trip = CompletedTripFixture.Build();
        var snapshot = TripSnapshotDto.FromDomain(trip);
        var operation = Capture(trip, DateTimeOffset.UtcNow, PaymentProviderMode.TimeoutBeforeEffect);

        var receipt = PaymentReceiptV1.From(operation);
        Assert.Equal("CAPTURE_PENDING", receipt.PaymentStatus);
        Assert.Equal("Checking payment status", receipt.ResultLabel);
        Assert.Equal("COMPLETED", snapshot.State);
        Assert.Equal(trip.Version, snapshot.StatusVersion);
    }

    [Fact]
    public void Capture_requiring_review_keeps_completed_trip_and_exposes_review_receipt()
    {
        var trip = CompletedTripFixture.Build();
        var snapshot = TripSnapshotDto.FromDomain(trip);
        var now = DateTimeOffset.UtcNow;
        var operation = Capture(trip, now,
            PaymentProviderMode.TimeoutBeforeEffect,
            PaymentProviderMode.TimeoutBeforeEffect,
            PaymentProviderMode.TimeoutBeforeEffect);

        Assert.Equal(PaymentOperationState.RequiresReview, operation.State);
        var receipt = PaymentReceiptV1.From(operation);
        Assert.Equal("REQUIRES_REVIEW", receipt.PaymentStatus);
        Assert.Equal("Payment needs review", receipt.ResultLabel);
        Assert.Equal("COMPLETED", snapshot.State);
        Assert.Equal(trip.Version, snapshot.StatusVersion);
        Assert.True(trip.State == global::Trip.Domain.TripState.Completed);
    }

    [Fact]
    public void Successful_capture_receipt_and_completed_trip_agree()
    {
        var trip = CompletedTripFixture.Build();
        var operation = Capture(trip, DateTimeOffset.UtcNow, PaymentProviderMode.Success);

        var receipt = PaymentReceiptV1.From(operation);
        Assert.Equal("CAPTURED", receipt.PaymentStatus);
        Assert.Equal("Payment completed", receipt.ResultLabel);
        Assert.Equal("COMPLETED", TripSnapshotDto.FromDomain(trip).State);
    }
}
