# Test quality, scenarios and review

## Discriminating checks

| Check | Real failure detected | Observable oracle / negative control |
|---|---|---|
| BookingCoordinateSummaryTest | Manual longitude 181 visually presented as -179 while submit rejects raw value | Original parser produces one failed test out of two; fixed parser returns null, valid +/-180 controls retained |
| BookingCompactLayoutTest | Summary/fields/Submit clipped in constrained window or text scaling | Visible action after semantic scrolling, explicit event list empty before click and exactly one Submit afterward; no native/tile claim |
| BookingActivityRecreationTest | Lost inputs/selected target, stale validation, duplicate request after Activity replacement | NotSame Activity, Same ViewModel, displayed coordinates/selection, zero invalid requests and exactly one valid attempted request across subsequent recreation; failing repository never fabricates Created |
| CoreScreenAccessibilityTest | ATF findings on production surfaces and meaningful state families | Existing strict helper outcome must equal executed PASS; infrastructure and not-executed outcomes fail ordinary assertion |
| Existing accessibility negative control | Checker silently stops detecting undersized targets | Real 24dp control must produce CheckExecutedWithViolations; successful detection is not a PASS for that control |
| Existing outcome tests | Generic tool failure wrongly labelled a finding or empty success | Exception/error classification tests retained; no suppression or removed assertion |

Core fixtures dispatch no backend commands. Offer tests use the existing query
surface extracted into a content function; its fail-closed lifecycle-state
handling is unchanged. Trip Detail tests call the actual production placeholder
content, rather than duplicating a mock screen. Its business completeness is
still unproven.

## Focused scenario review

Relevant dimensions: Rider/Driver roles; empty/invalid/nonfinite/boundary input;
double submit and same-key retry; loading/failure/retry/remount; Activity
recreation and background return; small window, large font and keyboard;
network/TLS/partial tiles; session/assignment invalidation; PIN privacy and
backend authority. These map to existing use-case/Driver tests, new Booking
checks and explicitly unexecuted platform walkthroughs. Dataset scale, pricing,
refunds and marketing compliance are outside this presentation change; no such
logic or storage boundary changed.

## Review outcome

An independent read-only simplification review found a false-positive test risk:
string fixture routing could silently render a default state under a misspelled
label. Every family now rejects unknown names, including the final route. The
review also prompted an explicit AndroidJUnit4 runner for Activity recreation.
No code was edited by the delegate. Optional helper extractions were not needed
for the small retry transition or established Activity observation pattern.

Inline review checks: server authority and CreateRide identity ownership remain
in the existing ViewModel/use case; no backend changes, public model additions,
PIN persistence or logging; debug test host is non-exported and excluded from
release. Source and raw evidence failures are retained, not weakened away.

Threat model: protected assets are session/assignment authority, Pickup PIN and
location privacy. New tests use synthetic identity/coordinate fixtures; production
manual input stays transient in the existing state holder. The map is only input
and visualization. No credential source, signing policy, telemetry route or
server contract changes. No claim of a full dependency vulnerability audit.

Fresh independent A review is required for Rider Booking presentation/state
mapping; B review for Driver/query and permission/tracking boundaries; C review
for notification/session/privacy evidence. No review was posted to others.
