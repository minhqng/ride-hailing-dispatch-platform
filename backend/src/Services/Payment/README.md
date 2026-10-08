# Payment runtime and Mobile contract

Development simulator routes are local controls, not authenticated Mobile APIs.
Trip/Saga owns creation and durable storage of `operationKey` before sending any
Authorize/Capture/Void command. Redelivery preserves that key. Reusing a key with
changed trip/type/amount/currency/authorization reference returns conflict.
Ordinary POST replay returns the canonical current result and never retries work.

`Contracts/PaymentContracts.cs` defines six v1 events and a safe receipt view.
Events are recorded in `payment_events` in the same transaction as state; event
identity is stable for an operation/state. Broker publishing requires a later
Outbox relay; no best-effort publish is used as a substitute for that relay.

Receipt PENDING/CAPTURE_PENDING means checking status, never definite failure.
The amount/currency originate in the trusted Trip/Fare request, not mobile input.
Trip decides Trip transitions; these events never write its database. A/D still
need to approve the wire contract and connect the authenticated receipt route.
