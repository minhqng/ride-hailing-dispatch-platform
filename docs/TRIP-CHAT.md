# Trip Chat (pilot)

Trip-scoped text chat between the Rider who owns a ride and the Driver
currently assigned to it. Backend only: no WebSocket/push, no media, no
Gateway/Android changes in this slice.

## Endpoints

All endpoints require a bearer principal with either the `Rider` or `Driver`
role. The authenticated subject and its role are the only identity input; a
request-supplied `senderRole`/`senderId` is ignored.

### `POST /rides/{tripId:guid}/messages`

Request (both fields optional except `body`):

```json
{ "body": "I'm at the corner near the coffee shop", "clientMessageId": "local-42" }
```

`clientMessageId` is optional, trimmed, and capped at 64 characters. It is a
sender-scoped retry key: replaying the same key with the same normalized body
returns the original message with `200 OK` instead of creating a duplicate.
Reusing a key with a different body returns `409 CHAT_DUPLICATE_KEY`. A
replayed key does not consume the flood budget.

`201 Created`:

```json
{
  "id": "6f0c5d61-7f5d-4d4e-9f74-1f52f1f0a7e2",
  "tripId": "0e0e0f1e-8f6c-4a16-9a5d-4b5f8f06d2c1",
  "senderRole": "RIDER",
  "senderId": "rider-123",
  "body": "I'm at the corner near the coffee shop",
  "createdAt": "2026-11-27T14:03:11.482Z"
}
```

The server trims the body, stores 1..500 characters, rejects control
characters (including embedded newlines/tabs) with `400 VALIDATION_FAILED`,
and derives `senderRole` from the Trip row: `RIDER` when the subject is
`rider_id`, otherwise `DRIVER` when it equals `assigned_driver_id`.

### `GET /rides/{tripId:guid}/messages?afterId={guid?}&limit={1..100}`

- `limit` defaults to `50`; out-of-range values are `400 VALIDATION_FAILED`.
- `afterId` is exclusive and must belong to this ride.
- Items are ordered oldest to newest by `(created_at, id)`.
- `nextAfterId` is the id of the last returned item, or `null` when the page
  is empty. Pass it back as `afterId` to fetch newer messages.
- `otherLastReadMessageId` / `otherLastReadAt` describe the other
  participant's cursor, or `null` when they have not read anything.
- `unreadCount` counts the other participant's messages newer than the
  caller's own cursor; the caller's own messages never count.

```json
{
  "items": [ { "id": "...", "tripId": "...", "senderRole": "DRIVER", "senderId": "driver-9", "body": "On my way", "createdAt": "..." } ],
  "nextAfterId": "1d3a...",
  "otherLastReadMessageId": "9b71...",
  "otherLastReadAt": "2026-11-27T14:04:02.117Z",
  "unreadCount": 1
}
```

### `POST /rides/{tripId:guid}/messages/read`

Request:

```json
{ "lastMessageId": "6f0c5d61-7f5d-4d4e-9f74-1f52f1f0a7e2" }
```

`200 OK`:

```json
{
  "lastReadMessageId": "6f0c5d61-7f5d-4d4e-9f74-1f52f1f0a7e2",
  "lastReadAt": "2026-11-27T14:05:10.004Z",
  "unreadCount": 0
}
```

The message must belong to this ride (`400 VALIDATION_FAILED` otherwise) and
the caller must be a participant (`404 TRIP_NOT_FOUND`). The cursor is
monotonic: replaying the same id is idempotent and keeps the original
`lastReadAt`; sending an older id is accepted but never moves the cursor
backwards.

### `GET /rides/{tripId:guid}/messages/unread`

Badge-polling summary for the caller:

```json
{ "unreadCount": 2, "lastMessageId": "6f0c..." }
```

`lastMessageId` is the newest message in the conversation, or `null` when the
chat has no messages. `unreadCount` follows the same rule as the page field.

## Who may chat

- The Rider whose subject equals `trips.rider_id`.
- The Driver whose subject equals the current `trips.assigned_driver_id`.
- Any other authenticated account receives `404 TRIP_NOT_FOUND`, identical to
  a nonexistent trip, so chat does not reveal ride existence. Role
  authentication failures use the standard `401 UNAUTHENTICATED` /
  `403 FORBIDDEN` envelopes.

Assignment changes (Ride Rescue) move chat visibility to the new assigned
Driver; the previous Driver loses access because authorization is re-derived
from the current row.

## Trip states

Chat is open only while the Trip is in an assigned or active state:

`DRIVER_RESERVED`, `DRIVER_ACCEPTED`, `DRIVER_ARRIVED`, `READY_TO_START`,
`IN_PROGRESS`.

`MATCHING`, `RECOVERING`, `COMPLETED`, `CANCELLED` and `MATCH_FAILED` return
`409 CHAT_CLOSED` for send, history read, read-receipt writes and unread
polling. Terminal history is retained in `trip_chat_messages` and read cursors
in `trip_chat_reads`, but neither is exposed by these endpoints after the ride
ends.

## Limits and storage

- Table `trip_chat_messages`: `id uuid` primary key, `trip_id uuid` FK to
  `trips`, `sender_id text`, `sender_role text` (`RIDER`/`DRIVER`),
  `body varchar(500)`, `client_message_id varchar(64) NULL`,
  `created_at timestamptz`.
- Index `ix_trip_chat_messages_trip_created` on `(trip_id, created_at, id)`.
- Partial unique index `ux_trip_chat_messages_client_key` on
  `(trip_id, sender_id, client_message_id)` where `client_message_id IS NOT NULL`.
- Table `trip_chat_reads`: `trip_id uuid` FK to `trips`, `participant_role text`
  (`RIDER`/`DRIVER`), `participant_id text`, `last_read_message_id uuid`,
  `last_read_at timestamptz`; primary key
  `(trip_id, participant_role, participant_id)`.
- Flood guard: at most 20 accepted messages per sender per trip in a rolling
  minute, returning `429 CHAT_RATE_LIMITED` and `Retry-After: 60`. The guard is
  process-local and in-memory; it is not shared across Trip instances or
  restarts. Idempotent replays bypass the budget.
- Migration: `20261127150000_AddTripChatReceipts` (adds the receipts table,
  `client_message_id` and its partial unique index). Prior migrations are
  unchanged; startup migration is unchanged from the existing deployment
  configuration.

## Android polling recommendation

Poll with a short interval only while the chat screen is visible (for example
every 2-3 seconds), and stop when the app is backgrounded. Keep the last
`nextAfterId` as the cursor:

1. First open: `GET /rides/{tripId}/messages?limit=50`.
2. Store `nextAfterId` from the response.
3. Poll `GET /rides/{tripId}/messages?afterId={cursor}`; append returned items
   and advance the cursor to the new `nextAfterId`.
4. After rendering visible messages, `POST .../messages/read` with the newest
   rendered id. The response's `unreadCount` and the `otherLastRead*` fields
   drive the read indicator.
5. For a background badge, poll `GET .../messages/unread` instead of the full
   page; use `unreadCount` and change in `lastMessageId`.
6. On `409 CHAT_CLOSED`, stop polling and show the existing ride state.
7. On `404 TRIP_NOT_FOUND`, stop polling and reconcile the ride.

Sends accept an optional `clientMessageId`. Generate one per logical message
and reuse it when retrying after a timeout; a replay returns `200 OK` with the
original row, while a body mismatch is `409 CHAT_DUPLICATE_KEY`.

## Known gaps

- No push/WebSocket/live delivery; polling only.
- No media, location, or structured message types.
- No typing indicators, delivery state, edit/delete, or per-message read
  watermarks (only each participant's latest cursor is stored).
- No retention or deletion policy; messages and cursors are append-only and
  kept with the Trip.
- No cross-instance rate limiting and no abuse review tooling.
- Chat closes at terminal state, so receipts/history UI cannot read it after
  completion until a read-only history policy is added.
- No moderation/reporting, profanity filtering, or PII redaction.
- `clientMessageId` is scoped to one `(trip, sender)`; it is not a global
  deduplication key across trips or devices.
