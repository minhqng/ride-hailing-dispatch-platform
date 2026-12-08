using Trip.Application;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Tests.Application;

// Pure application/domain proofs for the internal mock PSP. No Docker and no
// web host: these are the same rules the endpoints and the Trip aggregate use.
public sealed class SandboxPaymentTests
{
    private static readonly DateTime Now = new(2026, 12, 8, 9, 0, 0, DateTimeKind.Utc);
    private static readonly Guid TripId = Guid.Parse("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee");

    private static Trip.Domain.Trip CreateTrip() =>
        Trip.Domain.Trip.Create(TripId, "sandbox-rider-1",
            new GeoPoint(10.772, 106.698), new GeoPoint(10.818, 106.652),
            new FareSnapshot(131_153, "VND", "p1-v1", Now), Now);

    [Fact]
    public void First_online_paid_timestamp_and_session_are_immutable()
    {
        var trip = CreateTrip();
        var session = Guid.NewGuid();

        Assert.True(trip.MarkOnlinePaid(session, Now.AddTicks(1)));
        var firstPaidAt = trip.OnlinePaidAt;
        var version = trip.Version;
        Assert.NotNull(firstPaidAt);
        Assert.Equal(session, trip.OnlinePaymentSessionId);
        Assert.Equal(0, firstPaidAt!.Value.Ticks % TimeSpan.TicksPerMicrosecond);
        Assert.Equal(DateTimeKind.Utc, firstPaidAt.Value.Kind);

        var otherSession = Guid.NewGuid();
        Assert.False(trip.MarkOnlinePaid(otherSession, Now.AddHours(2)));
        Assert.Equal(firstPaidAt, trip.OnlinePaidAt);
        Assert.Equal(session, trip.OnlinePaymentSessionId);
        Assert.Equal(version, trip.Version);
    }

    [Fact]
    public void Cancelled_trip_is_rejected_without_mutation()
    {
        var trip = CreateTrip();
        Assert.True(trip.CancelBeforeStart(Now.AddMinutes(1)).Applied);
        var version = trip.Version;

        Assert.Throws<InvalidOperationException>(() =>
            trip.MarkOnlinePaid(Guid.NewGuid(), Now.AddMinutes(2)));
        Assert.Null(trip.OnlinePaidAt);
        Assert.Null(trip.OnlinePaymentSessionId);
        Assert.Equal(version, trip.Version);
    }

    [Fact]
    public void Session_expires_after_fifteen_minutes_and_cannot_be_paid()
    {
        var session = SandboxPaymentSession.Create(
            Guid.NewGuid(), TripId, "sandbox-rider-1", 131_153, "VND",
            Now, SandboxPaymentPolicy.SessionLifetime);

        Assert.Equal("PENDING", SandboxPaymentPolicy.EffectiveStatus(
            session.Status, session.ExpiresAt, Now.AddMinutes(14).AddSeconds(59)));
        Assert.Equal("EXPIRED", SandboxPaymentPolicy.EffectiveStatus(
            session.Status, session.ExpiresAt, Now.AddMinutes(15)));

        Assert.False(session.ExpireIfNeeded(Now.AddMinutes(14).AddSeconds(59)));
        Assert.Equal("PENDING", session.Status);
        Assert.True(session.ExpireIfNeeded(Now.AddMinutes(15)));
        Assert.Equal("EXPIRED", session.Status);
        Assert.False(session.MarkPaid(Now.AddMinutes(16)));
        Assert.Null(session.PaidAt);
    }

    [Fact]
    public void Online_paid_status_outranks_cash_collected_and_pending()
    {
        Assert.Equal("ONLINE_PAID",
            SandboxPaymentPolicy.ResolvePaymentStatus(Now, Now.AddMinutes(-1)));
        Assert.Equal("CASH_COLLECTED",
            SandboxPaymentPolicy.ResolvePaymentStatus(null, Now));
        Assert.Equal("CASH_PENDING_COLLECTION",
            SandboxPaymentPolicy.ResolvePaymentStatus(null, null));
    }

    [Fact]
    public void Foreign_rider_and_cancelled_trip_are_rejected_by_the_start_policy()
    {
        Assert.Equal(SandboxStartDecision.NotFound,
            SandboxPaymentPolicy.DecideStart(true, true, false, "COMPLETED"));
        Assert.Equal(SandboxStartDecision.NotFound,
            SandboxPaymentPolicy.DecideStart(true, false, false, null));
        Assert.Equal(SandboxStartDecision.PaymentNotApplicable,
            SandboxPaymentPolicy.DecideStart(true, true, true, "CANCELLED"));
        Assert.Equal(SandboxStartDecision.Disabled,
            SandboxPaymentPolicy.DecideStart(false, true, true, "COMPLETED"));
        Assert.Equal(SandboxStartDecision.Start,
            SandboxPaymentPolicy.DecideStart(true, true, true, "COMPLETED"));
    }

    [Fact]
    public void Signed_payload_is_hex_hmac_and_tampering_fails()
    {
        const string secret = "sandbox-test-secret";
        var session = Guid.NewGuid();
        var issuedAt = SandboxPaymentPolicy.FormatIssuedAt(Now);
        var signature = SandboxPaymentSignature.Sign(
            secret, session, SandboxPaymentStatus.Paid, issuedAt);

        Assert.Equal(
            Expected(secret, session, SandboxPaymentStatus.Paid, issuedAt),
            signature);
        Assert.True(SandboxPaymentSignature.Verify(
            secret, session, SandboxPaymentStatus.Paid, issuedAt, signature));
        Assert.False(SandboxPaymentSignature.Verify(
            secret, session, SandboxPaymentStatus.Cancelled, issuedAt, signature));

        static string Expected(
            string secret, Guid sessionId, string outcome, string issuedAt)
        {
            using var hmac = new System.Security.Cryptography.HMACSHA256(
                System.Text.Encoding.UTF8.GetBytes(secret));
            var hash = hmac.ComputeHash(System.Text.Encoding.UTF8.GetBytes(
                SandboxPaymentSignature.Payload(sessionId, outcome, issuedAt)));
            return Convert.ToHexString(hash).ToLowerInvariant();
        }
    }
}
