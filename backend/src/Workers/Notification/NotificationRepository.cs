using Dapper;
using Npgsql;

namespace Notification;

public sealed class NotificationRepository(NpgsqlDataSource dataSource)
{
    public async Task<NotificationDelivery> RecordAttemptAsync(
        string notificationId, string resourceId, string eventType,
        DateTimeOffset now, CancellationToken cancellationToken)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(notificationId);
        ArgumentException.ThrowIfNullOrWhiteSpace(resourceId);
        ArgumentException.ThrowIfNullOrWhiteSpace(eventType);
        await using var connection = await dataSource.OpenConnectionAsync(cancellationToken);
        var row = await connection.QuerySingleOrDefaultAsync<NotificationDeliveryRow>(new CommandDefinition(
            """
            INSERT INTO notification_deliveries
                (notification_id, resource_id, event_type, state, attempt_count, updated_at)
            VALUES (@NotificationId, @ResourceId, @EventType, 'Pending', 1, @Now)
            ON CONFLICT (notification_id) DO UPDATE
            SET attempt_count = notification_deliveries.attempt_count + 1,
                updated_at = GREATEST(notification_deliveries.updated_at, EXCLUDED.updated_at)
            WHERE notification_deliveries.resource_id = EXCLUDED.resource_id
              AND notification_deliveries.event_type = EXCLUDED.event_type
            RETURNING notification_id AS "NotificationId", resource_id AS "ResourceId",
                      event_type AS "EventType", state AS "State",
                      attempt_count AS "AttemptCount", updated_at AS "UpdatedAt"
            """, new { NotificationId = notificationId, ResourceId = resourceId, EventType = eventType, Now = now },
            cancellationToken: cancellationToken));
        return row?.ToDelivery() ?? throw new InvalidOperationException(
            "Notification identity reused with different content.");
    }

    private sealed class NotificationDeliveryRow
    {
        public string NotificationId { get; init; } = string.Empty;
        public string ResourceId { get; init; } = string.Empty;
        public string EventType { get; init; } = string.Empty;
        public string State { get; init; } = string.Empty;
        public int AttemptCount { get; init; }
        public DateTimeOffset UpdatedAt { get; init; }

        public NotificationDelivery ToDelivery() => new(NotificationId, ResourceId, EventType,
            Enum.Parse<DeliveryAttemptState>(State, ignoreCase: true), AttemptCount, UpdatedAt);
    }
}
