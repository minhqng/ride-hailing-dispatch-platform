using System.Collections.Concurrent;

namespace Notification;

public enum DeliveryAttemptState
{
    Pending,
    Delivered,
    RetryableFailure,
    PermanentFailure
}

public sealed record NotificationDelivery(
    string NotificationId,
    string ResourceId,
    string EventType,
    DeliveryAttemptState State,
    int AttemptCount,
    DateTimeOffset UpdatedAt);

/// <summary>
/// In-memory W4 worker skeleton. Notification-owned DB schema/atomic dedup
/// arrives with the W9 consumer; this store cannot write business databases.
/// </summary>
public sealed class NotificationStore
{
    private readonly ConcurrentDictionary<string, NotificationDelivery> _deliveries = new(StringComparer.Ordinal);

    public NotificationDelivery RecordAttempt(
        string notificationId, string resourceId, string eventType, DateTimeOffset now)
    {
        if (string.IsNullOrWhiteSpace(notificationId)) throw new ArgumentException("Notification ID required.");
        if (string.IsNullOrWhiteSpace(resourceId)) throw new ArgumentException("Resource ID required.");
        if (string.IsNullOrWhiteSpace(eventType)) throw new ArgumentException("Event type required.");
        return _deliveries.AddOrUpdate(notificationId,
            _ => new NotificationDelivery(notificationId, resourceId, eventType,
                DeliveryAttemptState.Pending, 1, now),
            (_, existing) =>
        {
            if (existing.ResourceId != resourceId || existing.EventType != eventType)
                throw new InvalidOperationException("Notification identity reused with different content.");
            return existing with { AttemptCount = existing.AttemptCount + 1, UpdatedAt = now > existing.UpdatedAt ? now : existing.UpdatedAt };
        });
    }

    public IReadOnlyCollection<NotificationDelivery> Snapshot() => _deliveries.Values.ToArray();
}

public sealed class NotificationDeliveryRecorder(
    NotificationStore? store,
    NotificationRepository? repository)
{
    public Task<NotificationDelivery> RecordAttemptAsync(
        string notificationId, string resourceId, string eventType,
        DateTimeOffset now, CancellationToken cancellationToken = default) =>
        repository is not null
            ? repository.RecordAttemptAsync(notificationId, resourceId, eventType, now, cancellationToken)
            : Task.FromResult(store!.RecordAttempt(notificationId, resourceId, eventType, now));
}
