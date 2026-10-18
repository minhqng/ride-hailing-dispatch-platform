using System.Text.Json.Serialization;

namespace Notification;

// AccountId is trusted broker routing context. It is NEVER included in the FCM data payload.
[JsonUnmappedMemberHandling(JsonUnmappedMemberHandling.Disallow)]
public sealed record NotificationSignal(Guid NotificationId, string AccountId, string ResourceType,
    string ResourceId, string EventType)
{
    public void Validate()
    {
        if (NotificationId == Guid.Empty || string.IsNullOrWhiteSpace(AccountId) || AccountId.Length > 128 ||
            !Guid.TryParse(ResourceId, out _) || ResourceType is not ("Trip" or "Payment") ||
            EventType is not ("TripChanged" or "PaymentChanged")) throw new ArgumentException("Invalid notification signal.");
        if ((ResourceType == "Trip") != (EventType == "TripChanged")) throw new ArgumentException("Resource/event mismatch.");
    }
    public Dictionary<string, string> Data() => new() {
        ["notificationId"] = NotificationId.ToString("D"), ["resourceType"] = ResourceType,
        ["resourceId"] = ResourceId, ["eventType"] = EventType
    };
}

public enum SendOutcome { Delivered, Retryable, InvalidToken, PermanentFailure }
public interface INotificationSender
{
    Task<SendOutcome> SendAsync(string token, NotificationSignal signal, CancellationToken ct);
}
