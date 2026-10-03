# Driver boundary (W03 skeleton)

Shape per `docs/05B-member-b-matching-live-mobility.md` W3:
`Api / Application / Domain / Infrastructure / Messaging / Observability`.

Status: skeleton only. Business logic deferred:
- FSM/OCC/fencing → W04/W06/W07
- Location ingest → W04
- Redis projection → W04
- Outbox → W09
- Observability/metrics → W12

Isolation: owns `driver_db` only. Never references Matching/Trip DB.
See `README.md` at service root.
