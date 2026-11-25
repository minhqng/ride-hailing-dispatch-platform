using System.Diagnostics;
using RideHailing.Security;

namespace Security.Tests;

public sealed class PickupPinSecurityTests
{
    private static readonly DateTimeOffset Now = new(2026, 11, 25, 12, 0, 0, TimeSpan.Zero);

    [Fact]
    public void Bounded_wrong_attempts_lock_the_challenge_without_extending_the_lock()
    {
        var policy = new PickupPinAttemptPolicy(maxAttempts: 3, attemptWindow: TimeSpan.FromMinutes(5),
            lockout: TimeSpan.FromMinutes(10));
        var state = new PickupPinAttemptState();

        for (var attempt = 1; attempt <= 3; attempt++)
        {
            var decision = policy.Evaluate(state, Now);
            Assert.True(decision.Allowed);
            Assert.Equal(4 - attempt, decision.RemainingAttempts);
            state = policy.RecordFailure(state, Now);
        }

        var locked = policy.Evaluate(state, Now.AddMinutes(1));
        Assert.False(locked.Allowed);
        Assert.Equal(TimeSpan.FromMinutes(9), locked.RetryAfter);
        Assert.True(locked.State.IsLocked(Now.AddMinutes(1)));

        var stillLocked = policy.RecordFailure(state, Now.AddMinutes(2));
        Assert.Equal(state.LockedUntil, stillLocked.LockedUntil);
        Assert.Equal(3, stillLocked.FailedAttempts);
    }

    [Fact]
    public void Lockout_expiry_and_success_restore_a_fresh_attempt_budget()
    {
        var policy = new PickupPinAttemptPolicy(maxAttempts: 2, attemptWindow: TimeSpan.FromMinutes(5),
            lockout: TimeSpan.FromMinutes(10));
        var state = policy.RecordFailure(policy.RecordFailure(new PickupPinAttemptState(), Now), Now);
        Assert.True(policy.Evaluate(state, Now).State.IsLocked(Now));

        var afterLockout = policy.Evaluate(state, Now.AddMinutes(11));
        Assert.True(afterLockout.Allowed);
        Assert.Equal(2, afterLockout.RemainingAttempts);

        var success = policy.RecordSuccess(Now.AddMinutes(11));
        Assert.Equal(0, success.FailedAttempts);
        Assert.Null(success.LockedUntil);
    }

    [Fact]
    public void Attempt_window_expiry_discards_old_failures()
    {
        var policy = new PickupPinAttemptPolicy(maxAttempts: 2, attemptWindow: TimeSpan.FromMinutes(5),
            lockout: TimeSpan.FromMinutes(10));
        var state = policy.RecordFailure(new PickupPinAttemptState(), Now);

        var afterWindow = policy.Evaluate(state, Now.AddMinutes(6));
        Assert.True(afterWindow.Allowed);
        Assert.Equal(2, afterWindow.RemainingAttempts);
        Assert.Equal(0, afterWindow.State.FailedAttempts);
    }

    [Fact]
    public void Negative_persisted_attempt_count_is_rejected()
    {
        var policy = PickupPinAttemptPolicy.Default;
        Assert.Throws<ArgumentOutOfRangeException>(() =>
            policy.Evaluate(new PickupPinAttemptState(FailedAttempts: -1), Now));
    }

    [Theory]
    [InlineData("pin")]
    [InlineData("pickupPin")]
    [InlineData("clear_pin")]
    [InlineData("challenge-pin")]
    [InlineData("pickupChallengeSecret")]
    [InlineData("verificationCode")]
    public void Secret_field_names_are_detected(string name) =>
        Assert.True(PickupPinPrivacy.IsSecretFieldName(name));

    [Theory]
    [InlineData("resourceId")]
    [InlineData("eventType")]
    [InlineData("shipping")]
    [InlineData("notificationId")]
    public void Non_secret_field_names_are_not_misclassified(string name) =>
        Assert.False(PickupPinPrivacy.IsSecretFieldName(name));

    [Fact]
    public void Numeric_secret_detection_and_redaction_never_returns_the_original_value()
    {
        Assert.True(PickupPinPrivacy.ContainsNumericSecret("pin=4821"));
        Assert.True(PickupPinPrivacy.ContainsNumericSecret("challenge: 123456"));
        Assert.False(PickupPinPrivacy.ContainsNumericSecret("reservation 6f1e2d3c-0a4b-4c5d-8e9f-1234567890ab"));
        Assert.False(PickupPinPrivacy.ContainsNumericSecret("attempt 123"));

        var redacted = PickupPinPrivacy.RedactNumericSecrets("pin=4821 challenge=123456");
        Assert.DoesNotContain("4821", redacted);
        Assert.DoesNotContain("123456", redacted);
        Assert.Contains("[REDACTED]", redacted);
    }

    [Fact]
    public void Trace_guard_rejects_pin_attributes_and_baggage()
    {
        using var activity = new Activity("pickup.verify").SetIdFormat(ActivityIdFormat.W3C).Start();
        activity.SetTag("trip.id", Guid.NewGuid().ToString("D"));
        PickupPinPrivacy.EnsureNoClearPin(activity);

        activity.SetTag("pickup.pin", "4821");
        Assert.Throws<InvalidOperationException>(() => PickupPinPrivacy.EnsureNoClearPin(activity));

        var baggageActivity = new Activity("pickup.verify.baggage").SetIdFormat(ActivityIdFormat.W3C).Start();
        baggageActivity.AddBaggage("clearPin", "4821");
        Assert.Throws<InvalidOperationException>(() => PickupPinPrivacy.EnsureNoClearPin(baggageActivity));
    }
}
