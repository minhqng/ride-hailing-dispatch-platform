# Findings and two-direction reproductions

## Booking landscape gesture trap

Original source: exact `1c6ad36f491ee243c8894c929bdc22be8a5ccbb7`, extracted
with `git archive` into the ignored build directory and built with the pinned
wrapper. API 36, 1920x720 pixels at 320dpi: 960x360dp screen, with system insets.
The original width-based native map is 340dp tall, larger than the usable window.

Fresh visible tiles rendered. A header swipe moved the map across the viewport;
a swipe through its center panned the native map and exposed no journey text.
A separate swipe at x=15px, outside the padded native surface, reached journey
summary and Submit. Screenshots and hierarchy receipts preserve all three steps.
The observed case is S2 usability degradation with a demonstrated legal gutter
alternative. It is not assumed S2 from the old report, nor proof of S0/S1.

Repair: bound native height to available constraints, expose Hide map before the
renderer, wrap selection chips and stack journey rows. The same short/wide
window now exposes summary and Submit through the explicit hide action and
ordinary content scrolling. Disabled Submit in the native fixture's empty form
is not a successful booking; enabled-action and event-count assertions are in
the focused Compose tests.

## Manual longitude mismatch

Cause: the summary called the native-tap parser, which wraps world-copy longitude.
Raw manual longitude 181 therefore displayed a selected point at -179 while
the canonical submit parser rejected 181. A regression against that original
parser ran two tests and failed exactly the invalid-longitude test. The repaired
summary constructs strict GeoPoint values and returns null on invalid input;
valid +/-180 controls remain. Canonical submit range and use-case ownership are
unchanged. Raw negative-control XML and fresh green JVM XML are retained.

## Recovery actions clipped by large text

Five realistic 320x240dp / fontScale=2 cases failed before repair: shared error,
empty and conflict actions, Driver UNKNOWN/Reconcile, Booking offline/Retry.
All five passed after bounded scrolling was added. A sixth nested-error control
guards the shared panel when its parent already scrolls, preventing an unbounded
nested scroll container. No business callbacks, retry identities or state mapping
were changed.

## Accessibility warnings and loading semantics

The first WARNING-level core run executed 40 cases and failed seven: disabled
Login/PIN content measured about 1.86..2.34 contrast; Driver Home error-colored
text on its grey card measured 3.86. Reports are preserved. Repair uses existing
surfaceVariant/onSurfaceVariant tokens; controls remain disabled and status text
remains explicit. No finding category or matcher was suppressed.

Two additional semantic regressions ran red in the existing resilience suite
(five tests, two failures): a spinner replaced its button's action name, and a
loading message had no polite live region. Parent action names and single merged
status announcements now carry meaning; decorative progress semantics are cleared.
PIN transient storage, filtering, masking and reset policy remain unchanged.

## Platform/tooling observations

- API 37.2 failed before ATF with Espresso's removed InputManager.getInstance
  reflection call. The 40-failure receipt is infrastructure evidence, not findings.
- API 36 initial boot and software-GPU runs encountered System UI ANR overlays;
  the hardware-key-only configuration change did not resolve the gesture probe.
  The same unmodified gesture assertion passed after the task AVD used hardware
  graphics, four vCPUs and 4GB RAM. Final profile/results are separately recorded.
- A boot-incomplete invocation returned Gradle exit 0 without JUnit XML. It is
  NOT_RUN and never counted as PASS.
- AGP 9.4.1's host listener 1.0.1 threw ArrayIndexOutOfBoundsException from its
  concurrent ArrayList result collection. The
  [upstream correction](https://android.googlesource.com/platform/tools/base/+/8fa11269c6fffad7772fb7a1e6f6e9faed3f234c)
  replaces that collection with a concurrent queue. Published listener binaries
  1.0.1 and 1.0.6 lack that queue; 1.0.7 contains it. Engine/listener are narrowly
  pinned together to 1.0.7 on host configurations. App runtime and AGP are unchanged.
- The diagnostic `resolvableConfigurations` report itself threw a concurrent
  modification exception; it is retained as a diagnostic failure, not an accepted
  build gate. Actual host resolution and connected execution use the pinned pair.

Native TLS, partial tiles and camera lifecycle limits are documented separately;
no SDK/provider replacement or fake readiness was introduced.
