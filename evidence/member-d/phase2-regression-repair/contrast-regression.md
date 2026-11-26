# R-01 — Accessible text contrast repair

## Review reproduction (independent XML, API36 1080x1920 @420 software renderer)

`D:/d-phase2-review-evidence/presentation-195-420.xml`: 195 tests, 7 failures. Five were
`CoreScreenAccessibilityTest.productionSurfaceHasNoAccessibilityFindings` cases:

| Fixture | Reported foreground | Background | Ratio | View bounds |
|---|---|---|---|---|
| login-empty | `#79747E` | `#F6F8FB` | 4.28 | `[247,1310][833,1352]` |
| login-enabled | `#79747E` | `#F6F8FB` | 4.28 | `[247,1310][833,1352]` |
| login-recovering | `#79747E` | `#F6F8FB` | 4.28 | `[247,1310][833,1352]` |
| trip-unverified | `#B2B5B9` | `#F6F8FB` | 1.93 | `[396,1318][685,1371]` |
| trip-verified | `#B2B5B9` | `#F6F8FB` | 1.93 | `[396,1318][685,1371]` |

## Root cause (two distinct default/alpha paths, not a palette-wide problem)

1. **Login footer text** used `MaterialTheme.colorScheme.outline`. The production
   `lightColorScheme`/`darkColorScheme` never define `outline`, so Material 3 supplied its
   default `#79747E`, which composites to 4.28:1 on the light background. Supporting text is
   not an outline colour: it must use the semantic `onSurfaceVariant` token (`#44474E` →
   **8.74:1**).
2. **Disabled secondary action** rendered with Material 3's default disabled content colour,
   `onSurfaceVariant` at 38% alpha. Composited over `#F6F8FB` that is exactly
   `#B2B5B9` (channel math: 178.36/180.74/185.26 → 0xB2/0xB5/0xB9) and **1.93:1**. The
   disabled affordance is carried by the de-emphasised outline and the
   `enabled=false` semantics, not by unreadable text. `PrimaryButton` already supplied
   explicit disabled colours and was left unchanged.

## Production changes

- `auth/LoginScreen.kt`: login footer uses `colorScheme.onSurfaceVariant`.
- `designsystem/components/SecondaryButton.kt`: explicit
  `outlinedButtonColors(contentColor = primary, disabledContentColor = onSurfaceVariant)`.
- `driver/trip/DriverTripScreen.kt`: the “Unable to Pick Up” action now uses the shared
  `SecondaryButton` (same M3 outlined rendering, explicit accessible disabled content).
  `Start Ride` remains fail-closed: `canStart` is unchanged and pickup verification remains
  a server-owned prerequisite.

No threshold change, no checker suppression, no fixture-only palette, no fake enabled
actions.

## Deterministic proof

`presentation/src/test/.../W14ContrastPaletteTest.kt` (JVM, WCAG 2.x relative luminance):

- historical pairs must fail: `#79747E` on `#F6F8FB` ≈ 4.28 (< 4.5) and the 38%-alpha
  composite must equal `#B2B5B9` at ≈ 1.93 (< 4.5), in both themes;
- corrected production pairs must pass ≥ 4.5: `onSurfaceVariant`/`onSurface` against
  `background`, `surface`, `surfaceVariant`, and disabled primary content against
  `surfaceVariant`, for light and dark schemes.

## Device results (API36 1080x1920 @420, swiftshader_indirect)

Focused, per-case XML preserved before any rerun under
`run-20261126-1138-focused-a11y/`: all five previously failing identities PASS
(`login-empty.xml`, `login-enabled.xml`, `login-recovering.xml`, `trip-unverified.xml`,
`trip-verified.xml`).

The complete 40-case core accessibility class (including the strict
`W14AccessibilityNegativeControlTest` detection control) is part of the full presentation
suite in `presentation-connected-full.xml`; totals are recorded in
`regression-closure.md`.
