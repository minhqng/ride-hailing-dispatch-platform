# Mutation observability (F-02 §16)

## Counter boundaries

| Counter | Boundary | Class |
|---|---|---|
| Accept dispatch | `RealDriverAcceptCommands.dispatchCount`, incremented immediately before `DriverApiService.acceptTrip` | `OBSERVED_ZERO` in every recovery scenario |
| Start / Complete / Unable | Fixture `TripRepository` command methods in the probe (real production methods are the only callers) | `OBSERVED_ZERO` |
| GoOnline / GoOffline | Fixture `DriverRepository` commands | `OBSERVED_ZERO` |
| Offer query | Fixture `DriverOfferRepository.getCurrentOffer` read counter | `OBSERVED_NONZERO` for OFFER scenarios (reads are expected) |
| VerifyPickupPin (server) | No server port exists; production UI does not host PIN entry | `NOT_IN_PORT` |
| Reject / Offer expiry | No Offer command/expiry wire exists | `NOT_IN_PORT` |
| FGS/tracking start | Coordinator state + OS `dumpsys activity services` in each observation | `OBSERVED_ZERO` (recovery never starts capture) |

## Integrity notes

- An absent endpoint is reported as `NOT_IN_PORT`, never as a zero call count.
- The Accept counter is not a probe flag: it lives in the production adapter and increments only at the API call.
- The UI-level PIN submit callback is not a server `VerifyPickupPin` counter and is not reported as one.
- Counters reset with process destruction; the proof reads both pre-kill and post-relaunch observations, so the post-relaunch dispatch/mutation delta is established externally (both zero), not by assuming persistence.

## Receipts

Per-scenario `proof.json` under `recovery/<SCENARIO>/` contains `acceptDispatches`, `mutations {start, complete, unable, online, offline}`, `trip`, `driver`, `action`, `afterAction`, `fgs`, and the raw `adbCalls`. Example (DRIVER_ACCEPTED): `acceptDispatches: 0`, all mutations `0`, FGS `ABSENT_VERIFIED`, PIDs differ.
