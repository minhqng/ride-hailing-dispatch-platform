# Corrected E04 — Consumer absence and backlog recovery

This revision corrects interpretation of the three immutable historical runs.
RabbitMQ itself was not stopped. Consumers were absent while publishing
continued; this proves durable intake recovery under consumer absence, not
broker node loss, quorum loss, partition tolerance or W14 completion.

## Observed drain and retrospective accounting

| Run | Observed backlog | Observed drain seconds | Completed during drain | Arrivals during drain | Derived service rate | Derived effective arrival rate | Accounting identity seconds |
|---|---:|---:|---:|---:|---:|---:|---:|
| run1 | 599 | 14.648249200 | 926 | 327 | 63.215745947 | 22.323486960 | 14.648249200 |
| run2 | 599 | 15.001845300 | 924 | 325 | 61.592422900 | 21.664001561 | 15.001845300 |
| run3 | 594 | 14.832065900 | 922 | 328 | 62.162614852 | 22.114249101 | 14.832065900 |

The equation is a **independently verified prediction**, not an independent
prediction. Both rates divide final accounting totals by the same observed T:
mu = completed/T; lambda_effective = arrivals/T. Because completed minus arrivals
equals the initial backlog B, B/(mu-lambda_effective) must equal T. Agreement
checks arithmetic and accounting consistency; it does not validate capacity or
forecast recovery. Independent recovery prediction is NOT_MEASURED.

Publishing ceased during part of the drain. Treating arrivals as a continuing
50/s stream throughout recovery is inaccurate. Historical queue sampling began
after publisher.join and missed early drain; management and database observations
also lag and are not atomic. The revised runner preserves that sampling boundary
and records polling latency and counter-settling time rather than claiming a
complete queue-time curve.

Each historical run retained 1,000 inputs, rounds and receipts with an empty
final ready/unacked queue. Those counts support durable intake recovery. Historical
redelivery zeros were NOT_MEASURED by a valid detector; they are not retroactively
replaced with invented corrected values. New queue-scoped redelivery controls and
fresh campaign records are published separately in this evidence revision.

The intake experiment does not create Driver reservations or measure completed
assignments. C Payment/Notification topology remains a team dependency.
Original raw data and manifests are unchanged. Regenerate with
`python scripts/check-backlog-accounting.py`; verify with `--check`.
