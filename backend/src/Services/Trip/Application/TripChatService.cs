using Microsoft.EntityFrameworkCore;
using Npgsql;
using Trip.Domain;
using Trip.Infrastructure.Persistence;

namespace Trip.Application;

// Authenticated caller projection. Roles come from verified claims and the
// subject from the authentication handler; neither is accepted from the
// request body.
public sealed record TripChatActor(string SubjectId, bool HasRiderRole, bool HasDriverRole);

public enum TripChatStatus
{
    Ok,
    Replayed,
    NotFound,
    Closed,
    ValidationFailed,
    DuplicateKey,
    RateLimited,
    Unavailable,
}

public sealed record TripChatMessageDto(
    Guid Id, Guid TripId, string SenderRole, string SenderId, string Body, DateTime CreatedAt);

public sealed record TripChatPageDto(
    IReadOnlyList<TripChatMessageDto> Items,
    Guid? NextAfterId,
    Guid? OtherLastReadMessageId,
    DateTime? OtherLastReadAt,
    int UnreadCount);

public sealed record TripChatReadReceiptDto(
    Guid LastReadMessageId, DateTime LastReadAt, int UnreadCount);

public sealed record TripChatUnreadDto(int UnreadCount, Guid? LastMessageId);

public sealed record TripChatResult(
    TripChatStatus Status,
    TripChatMessageDto? Message = null,
    TripChatPageDto? Page = null,
    TripChatReadReceiptDto? Receipt = null,
    TripChatUnreadDto? Unread = null,
    string? ValidationMessage = null);

// Trip-scoped rider <-> assigned-driver text chat. Authorization is resolved
// from the row (rider_id / assigned_driver_id), so an unrelated account gets
// the same 404 as a missing Trip and cannot learn that it exists.
public sealed class TripChatService(TripDbContext db, TripChatRateLimiter rateLimiter)
{
    public const int DefaultLimit = 50;
    public const int MaxLimit = 100;

    public async Task<TripChatResult> SendAsync(
        Guid tripId, TripChatActor actor, string? rawBody, string? rawClientMessageId,
        CancellationToken ct = default)
    {
        if (!TripChatRules.TryNormalizeBody(rawBody, out var body))
        {
            return new TripChatResult(
                TripChatStatus.ValidationFailed,
                ValidationMessage: "Message body must be 1-500 characters with no control characters.");
        }

        if (!TripChatRules.TryNormalizeClientMessageId(rawClientMessageId, out var clientMessageId))
        {
            return new TripChatResult(
                TripChatStatus.ValidationFailed,
                ValidationMessage: $"clientMessageId must be at most {TripChatRules.MaxClientMessageIdLength} characters.");
        }

        try
        {
            var trip = await db.Trips.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            var senderRole = ResolveSenderRole(trip, actor);
            if (senderRole is null)
            {
                return new TripChatResult(TripChatStatus.NotFound);
            }

            if (!IsChatOpen(trip!.State))
            {
                return new TripChatResult(TripChatStatus.Closed);
            }

            // A replayed key must not consume flood budget: reconciliation is
            // free and returns exactly the original message.
            if (clientMessageId is not null)
            {
                var existing = await FindByClientKeyAsync(
                    tripId, actor.SubjectId, clientMessageId, ct);
                if (existing is not null)
                {
                    return ReplayResult(existing, body);
                }
            }

            var now = DateTime.UtcNow;
            if (!rateLimiter.TryAcquire(tripId, actor.SubjectId, now))
            {
                return new TripChatResult(TripChatStatus.RateLimited);
            }

            var message = TripChatMessage.Create(
                tripId, actor.SubjectId, senderRole, body, now, clientMessageId);
            db.ChatMessages.Add(message);
            await db.SaveChangesAsync(ct);
            return new TripChatResult(TripChatStatus.Ok, Message: ToDto(message));
        }
        catch (Exception ex) when (!ct.IsCancellationRequested && ex is
            NpgsqlException or DbUpdateException or TimeoutException)
        {
            // Concurrent duplicate keys surface as a unique-index violation.
            // Reconcile against the committed row instead of failing the send.
            if (clientMessageId is not null)
            {
                try
                {
                    db.ChangeTracker.Clear();
                    var existing = await FindByClientKeyAsync(
                        tripId, actor.SubjectId, clientMessageId, ct);
                    if (existing is not null)
                    {
                        return ReplayResult(existing, body);
                    }
                }
                catch (Exception replayEx) when (
                    !ct.IsCancellationRequested && replayEx is
                        NpgsqlException or DbUpdateException or TimeoutException)
                {
                    // Fall through to the stable 503 envelope.
                }
            }

            return new TripChatResult(TripChatStatus.Unavailable);
        }
    }

    public async Task<TripChatResult> ReadAsync(
        Guid tripId, TripChatActor actor, Guid? afterId, int limit,
        CancellationToken ct = default)
    {
        if (limit is < 1 or > MaxLimit)
        {
            return new TripChatResult(
                TripChatStatus.ValidationFailed,
                ValidationMessage: $"limit must be between 1 and {MaxLimit}.");
        }

        if (afterId == Guid.Empty)
        {
            return new TripChatResult(
                TripChatStatus.ValidationFailed,
                ValidationMessage: "afterId must be a non-empty message id.");
        }

        try
        {
            var trip = await db.Trips.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            var senderRole = ResolveSenderRole(trip, actor);
            if (senderRole is null)
            {
                return new TripChatResult(TripChatStatus.NotFound);
            }

            if (!IsChatOpen(trip!.State))
            {
                return new TripChatResult(TripChatStatus.Closed);
            }

            List<TripChatMessage> rows;
            if (afterId is { } cursorId)
            {
                var anchor = await db.ChatMessages.AsNoTracking()
                    .SingleOrDefaultAsync(x => x.MessageId == cursorId && x.TripId == tripId, ct);
                if (anchor is null)
                {
                    return new TripChatResult(
                        TripChatStatus.ValidationFailed,
                        ValidationMessage: "afterId is not a message on this ride.");
                }

                // Row-value keyset: ordered by (created_at, id), strictly after
                // the cursor. This keeps ties deterministic and never repeats
                // or skips a row when several messages share a timestamp.
                rows = await db.ChatMessages.FromSqlInterpolated($"""
                    SELECT *
                    FROM trip_chat_messages
                    WHERE trip_id = {tripId}
                      AND (created_at, id) > ({anchor.CreatedAt}, {cursorId})
                    ORDER BY created_at, id
                    LIMIT {limit}
                    """).AsNoTracking().ToListAsync(ct);
            }
            else
            {
                rows = await db.ChatMessages.AsNoTracking()
                    .Where(x => x.TripId == tripId)
                    .OrderBy(x => x.CreatedAt)
                    .ThenBy(x => x.MessageId)
                    .Take(limit)
                    .ToListAsync(ct);
            }

            var callerRead = await FindReadAsync(
                tripId, senderRole, actor.SubjectId, ct);
            var otherRead = await FindOtherReadAsync(trip, senderRole, ct);
            var unreadCount = await CountUnreadAsync(
                tripId, actor.SubjectId, callerRead, ct);

            var items = rows.Select(ToDto).ToList();
            return new TripChatResult(
                TripChatStatus.Ok,
                Page: new TripChatPageDto(
                    items,
                    items.Count == 0 ? null : items[^1].Id,
                    otherRead?.LastReadMessageId,
                    otherRead?.LastReadAt,
                    unreadCount));
        }
        catch (Exception ex) when (!ct.IsCancellationRequested && ex is
            NpgsqlException or DbUpdateException or TimeoutException)
        {
            return new TripChatResult(TripChatStatus.Unavailable);
        }
    }

    public async Task<TripChatResult> MarkReadAsync(
        Guid tripId, TripChatActor actor, Guid? lastMessageId, CancellationToken ct = default)
    {
        if (lastMessageId is null || lastMessageId == Guid.Empty)
        {
            return new TripChatResult(
                TripChatStatus.ValidationFailed,
                ValidationMessage: "lastMessageId must be a non-empty message id.");
        }

        try
        {
            var trip = await db.Trips.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            var participantRole = ResolveSenderRole(trip, actor);
            if (participantRole is null)
            {
                return new TripChatResult(TripChatStatus.NotFound);
            }

            if (!IsChatOpen(trip!.State))
            {
                return new TripChatResult(TripChatStatus.Closed);
            }

            var anchor = await db.ChatMessages.AsNoTracking()
                .SingleOrDefaultAsync(
                    x => x.MessageId == lastMessageId && x.TripId == tripId, ct);
            if (anchor is null)
            {
                return new TripChatResult(
                    TripChatStatus.ValidationFailed,
                    ValidationMessage: "lastMessageId is not a message on this ride.");
            }

            var now = DateTime.UtcNow;
            // Atomic monotonic upsert. The WHERE compares the canonical
            // (created_at, id) order, so a stale or concurrent request can
            // never move the cursor backwards. Replaying the same id is a
            // no-op, preserving the original lastReadAt.
            await db.Database.ExecuteSqlInterpolatedAsync($"""
                INSERT INTO trip_chat_reads AS r
                    (trip_id, participant_role, participant_id, last_read_message_id, last_read_at)
                VALUES ({tripId}, {participantRole}, {actor.SubjectId}, {anchor.MessageId}, {now})
                ON CONFLICT (trip_id, participant_role, participant_id) DO UPDATE
                SET last_read_message_id = EXCLUDED.last_read_message_id,
                    last_read_at = EXCLUDED.last_read_at
                WHERE ROW(
                    (SELECT m.created_at FROM trip_chat_messages AS m
                     WHERE m.id = EXCLUDED.last_read_message_id),
                    EXCLUDED.last_read_message_id
                ) > ROW(
                    (SELECT m.created_at FROM trip_chat_messages AS m
                     WHERE m.id = r.last_read_message_id),
                    r.last_read_message_id
                )
                """, ct);

            var read = await FindReadAsync(
                tripId, participantRole, actor.SubjectId, ct);
            if (read is null)
            {
                return new TripChatResult(TripChatStatus.Unavailable);
            }

            var unreadCount = await CountUnreadAsync(
                tripId, actor.SubjectId, read, ct);
            return new TripChatResult(
                TripChatStatus.Ok,
                Receipt: new TripChatReadReceiptDto(
                    read.LastReadMessageId, read.LastReadAt, unreadCount));
        }
        catch (Exception ex) when (!ct.IsCancellationRequested && ex is
            NpgsqlException or DbUpdateException or TimeoutException)
        {
            return new TripChatResult(TripChatStatus.Unavailable);
        }
    }

    public async Task<TripChatResult> UnreadAsync(
        Guid tripId, TripChatActor actor, CancellationToken ct = default)
    {
        try
        {
            var trip = await db.Trips.AsNoTracking()
                .SingleOrDefaultAsync(x => x.TripId == tripId, ct);
            var participantRole = ResolveSenderRole(trip, actor);
            if (participantRole is null)
            {
                return new TripChatResult(TripChatStatus.NotFound);
            }

            if (!IsChatOpen(trip!.State))
            {
                return new TripChatResult(TripChatStatus.Closed);
            }

            var read = await FindReadAsync(
                tripId, participantRole, actor.SubjectId, ct);
            var unreadCount = await CountUnreadAsync(
                tripId, actor.SubjectId, read, ct);
            var lastMessageId = await db.ChatMessages.AsNoTracking()
                .Where(x => x.TripId == tripId)
                .OrderByDescending(x => x.CreatedAt)
                .ThenByDescending(x => x.MessageId)
                .Select(x => (Guid?)x.MessageId)
                .FirstOrDefaultAsync(ct);

            return new TripChatResult(
                TripChatStatus.Ok,
                Unread: new TripChatUnreadDto(unreadCount, lastMessageId));
        }
        catch (Exception ex) when (!ct.IsCancellationRequested && ex is
            NpgsqlException or DbUpdateException or TimeoutException)
        {
            return new TripChatResult(TripChatStatus.Unavailable);
        }
    }

    private static TripChatResult ReplayResult(TripChatMessage existing, string body) =>
        string.Equals(existing.Body, body, StringComparison.Ordinal)
            ? new TripChatResult(TripChatStatus.Replayed, Message: ToDto(existing))
            : new TripChatResult(TripChatStatus.DuplicateKey);

    private Task<TripChatMessage?> FindByClientKeyAsync(
        Guid tripId, string senderId, string clientMessageId, CancellationToken ct) =>
        db.ChatMessages.AsNoTracking().SingleOrDefaultAsync(
            x => x.TripId == tripId &&
                 x.SenderId == senderId &&
                 x.ClientMessageId == clientMessageId,
            ct);

    private Task<TripChatRead?> FindReadAsync(
        Guid tripId, string participantRole, string participantId, CancellationToken ct) =>
        db.ChatReads.AsNoTracking().SingleOrDefaultAsync(
            x => x.TripId == tripId &&
                 x.ParticipantRole == participantRole &&
                 x.ParticipantId == participantId,
            ct);

    private async Task<TripChatRead?> FindOtherReadAsync(
        TripRecord trip, string callerRole, CancellationToken ct)
    {
        var otherRole = callerRole == TripChatRoles.Rider
            ? TripChatRoles.Driver
            : TripChatRoles.Rider;
        var otherId = callerRole == TripChatRoles.Rider
            ? trip.AssignedDriverId
            : trip.RiderId;
        return string.IsNullOrWhiteSpace(otherId)
            ? null
            : await FindReadAsync(trip.TripId, otherRole, otherId, ct);
    }

    // Unread means "messages from the other participant newer than my read
    // cursor". Own messages never count, and no cursor means everything from
    // the other participant is unread.
    private async Task<int> CountUnreadAsync(
        Guid tripId, string callerId, TripChatRead? read, CancellationToken ct)
    {
        if (read is null)
        {
            return await db.ChatMessages.AsNoTracking()
                .CountAsync(x => x.TripId == tripId && x.SenderId != callerId, ct);
        }

        var anchor = await db.ChatMessages.AsNoTracking()
            .Where(x => x.MessageId == read.LastReadMessageId)
            .Select(x => new { x.CreatedAt, x.MessageId })
            .SingleOrDefaultAsync(ct);
        if (anchor is null)
        {
            return await db.ChatMessages.AsNoTracking()
                .CountAsync(x => x.TripId == tripId && x.SenderId != callerId, ct);
        }

        return await db.Database.SqlQuery<int>($"""
            SELECT COUNT(*)::int AS "Value"
            FROM trip_chat_messages
            WHERE trip_id = {tripId}
              AND sender_id <> {callerId}
              AND (created_at, id) > ({anchor.CreatedAt}, {anchor.MessageId})
            """).SingleAsync(ct);
    }

    private static string? ResolveSenderRole(TripRecord? trip, TripChatActor actor)
    {
        if (trip is null)
        {
            return null;
        }

        if (actor.HasRiderRole &&
            string.Equals(trip.RiderId, actor.SubjectId, StringComparison.Ordinal))
        {
            return TripChatRoles.Rider;
        }

        if (actor.HasDriverRole &&
            string.Equals(trip.AssignedDriverId, actor.SubjectId, StringComparison.Ordinal))
        {
            return TripChatRoles.Driver;
        }

        return null;
    }

    private static bool IsChatOpen(string state)
    {
        try
        {
            return TripStateRules.IsChatOpen(TripStateRules.ParseCanonicalName(state));
        }
        catch (InvalidOperationException)
        {
            // Unknown persisted state fails closed for chat.
            return false;
        }
    }

    private static TripChatMessageDto ToDto(TripChatMessage message) =>
        new(message.MessageId, message.TripId, message.SenderRole,
            message.SenderId, message.Body, message.CreatedAt);
}
