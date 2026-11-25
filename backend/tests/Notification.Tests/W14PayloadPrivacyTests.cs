using System.Text.Json;

namespace Notification.Tests;

/// <summary>
/// W14-M01 final Mobile payload/privacy review. These are contract checks, not
/// a claim that a Firebase project or device delivery was exercised.
/// </summary>
public sealed class W14PayloadPrivacyTests
{
    private static NotificationSignal Signal() => new(
        Guid.Parse("11111111-1111-4111-8111-111111111111"),
        "account-sentinel",
        "Trip",
        "22222222-2222-4222-8222-222222222222",
        "TripChanged");

    [Fact]
    public void Fcm_data_payload_is_only_the_documented_signal_allowlist()
    {
        var data = Signal().Data();
        Assert.Equal(
            new[] { "eventType", "notificationId", "resourceId", "resourceType" },
            data.Keys.Order().ToArray());

        var serialized = JsonSerializer.Serialize(data);
        Assert.DoesNotContain("account-sentinel", serialized, StringComparison.Ordinal);
        Assert.DoesNotContain("pin", serialized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("payment", serialized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("fare", serialized, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain("driver", serialized, StringComparison.OrdinalIgnoreCase);
    }

    [Theory]
    [InlineData("pickupPin")]
    [InlineData("pin")]
    [InlineData("clearPin")]
    [InlineData("paymentSuccess")]
    [InlineData("paymentStatus")]
    [InlineData("assignedDriverId")]
    [InlineData("authoritativeState")]
    public void Unknown_business_or_pin_fields_cannot_enter_the_signal_contract(string field)
    {
        var json = $$"""
            {
              "notificationId": "11111111-1111-4111-8111-111111111111",
              "accountId": "account-sentinel",
              "resourceType": "Trip",
              "resourceId": "22222222-2222-4222-8222-222222222222",
              "eventType": "TripChanged",
              "{{field}}": "1234"
            }
            """;
        Assert.Throws<JsonException>(() => JsonSerializer.Deserialize<NotificationSignal>(json));
    }

    [Fact]
    public void Signal_validation_rejects_resource_and_event_mismatch()
    {
        Assert.Throws<ArgumentException>(() => new NotificationSignal(
            Guid.NewGuid(), "account", "Payment", Guid.NewGuid().ToString("D"), "TripChanged").Validate());
        Assert.Throws<ArgumentException>(() => new NotificationSignal(
            Guid.NewGuid(), "account", "Trip", "not-a-resource-id", "TripChanged").Validate());
    }
}
