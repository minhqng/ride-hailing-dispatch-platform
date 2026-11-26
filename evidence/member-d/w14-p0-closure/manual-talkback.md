# Manual TalkBack walkthrough

Rider: NOT_RUN. Driver: NOT_RUN. No human assistive-technology observation was
performed. Automated ATF/semantics results are separate from this gate.

On an authorized API 36 device/emulator with TalkBack installed and enabled,
record device/API, font/display scale, navigation mode, source SHA, service
fixture versus authenticated backend, and an actual observer's findings.

| Walk | Steps | Required observations |
|---|---|---|
| Rider with A | Login, Home, Booking, pickup/dropoff, review, Submit, Matching/RECOVERING, active Trip | Logical focus order, meaningful labels/selection, visible and spoken errors, manual map alternative, announced rechecking, no duplicate command |
| Driver with B | Login, Home, Online, Offer, Accept, Trip, Pickup PIN, Start/Complete | Canonical availability separate from tracking, permission explanation, offer expiry/conflict, masked PIN, failed verification explanation, reachable actions |

For each step check swipe traversal, explore-by-touch, action role/name, disabled
reason, status announcement, 48dp practical target, 200% text, keyboard/insets
and non-color information. Confirm decorative indicators are silent and text is
not redundantly announced. Verify that back navigation does not mutate a Trip.

If authentic server prerequisites are unavailable, run explicitly labelled
presentation fixtures for focus/announcement review and leave authenticated
flow acceptance NOT_RUN. Do not infer successful verification, Accept, Start
or Complete from a fixture. Do not record clear PIN, tokens or real coordinates.
