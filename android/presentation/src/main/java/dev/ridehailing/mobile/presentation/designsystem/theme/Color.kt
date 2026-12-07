package dev.ridehailing.mobile.presentation.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Old-TỚI brand palette for the Android shell.
// Warm sand/cream surfaces, navy ink, a vivid coral-orange primary and a
// restrained teal secondary keep the product recognisably TỚI while leaving
// operational status colours untouched.

/** Vivid old-TỚI coral used for primary fills and the raised booking action. */
val BrandCoral = Color(0xFFFF5A36)

/** Deep coral for small text/icons on cream and peach surfaces (WCAG AA). */
val BrandCoralInk = Color(0xFFBC3C0A)

/**
 * Coral used as the **container** of white label text.
 *
 * [BrandCoral] measures 3.10:1 against white, which fails the WCAG AA 4.5:1 bar
 * for normal-size (≤18.66 px bold) label text, so every filled action surface
 * takes this deeper coral instead: 5.54:1 against white and 5.05:1 on the sand
 * page. BrandCoral stays the vivid brand accent for icon-only and decorative
 * fills, where the non-text bar is 3:1 and 3.10:1 passes. One token, so a
 * filled action never re-derives its own contrast fix.
 */
val BrandCoralAction = BrandCoralInk

/** Soft peach used by selected navigation pills and brand tints. */
val BrandPeach = Color(0xFFFFE9E2)

/** Warm cream page background. */
val BrandSand = Color(0xFFF7F4EF)

/** Warm white for cards and the navigation surface. */
val BrandSurface = Color(0xFFFFFCF7)

/** Deep navy ink for headings, labels and dark surfaces. */
val BrandInk = Color(0xFF0E1220)
val BrandNavyDeep = Color(0xFF070A12)

/** Teal is the secondary accent for motion and confirmation affordances. */
val BrandTeal = Color(0xFF0B7A6F)
val BrandTealBright = Color(0xFF2DD4BF)
val BrandMint = Color(0xFFC9F2EA)
val BrandAmber = Color(0xFFA15C00)
val BrandAmberBright = Color(0xFFFFC24B)
val BrandMuted = Color(0xFF6A6F78)
val BrandLine = Color(0xFFE9E2DA)

// Backwards-compatible aliases used by existing screens.
val BrandNavy = BrandInk
val PrimaryBlue = BrandNavy
val PrimaryBlueDark = BrandNavyDeep
val AccentBlue = BrandTeal

val StatusSuccess = Color(0xFF16865C)
val StatusWarning = Color(0xFFB26A00)
val StatusError = Color(0xFFC0392B)
val StatusNeutral = Color(0xFF64748B)
val StatusInfo = Color(0xFF1D6FB8)

val StatusSuccessContainer = Color(0xFFDDF5E8)
val OnStatusSuccessContainer = Color(0xFF063D28)
val StatusWarningContainer = Color(0xFFFFEBC7)
val OnStatusWarningContainer = Color(0xFF452B00)
val StatusErrorContainer = Color(0xFFFFDAD6)
val OnStatusErrorContainer = Color(0xFF410002)
val StatusInfoContainer = Color(0xFFDCEEFF)
val OnStatusInfoContainer = Color(0xFF062B4A)

val LightBackground = BrandSand
val LightSurface = BrandSurface
val LightOnSurface = BrandInk
val LightOnSurfaceVariant = Color(0xFF5B6069)

val DarkBackground = BrandInk
val DarkSurface = Color(0xFF121827)
val DarkOnSurface = Color(0xFFF5EFE6)
val DarkOnSurfaceVariant = Color(0xFFD7CCC1)

val LightColorScheme = lightColorScheme(
    // Filled actions pair this primary with white label text, so it takes the
    // 5.54:1 action coral rather than the 3.10:1 vivid brand coral.
    primary = BrandCoralAction,
    onPrimary = Color.White,
    primaryContainer = BrandPeach,
    onPrimaryContainer = Color(0xFF4A1206),
    secondary = BrandTeal,
    onSecondary = Color.White,
    secondaryContainer = BrandMint,
    onSecondaryContainer = Color(0xFF03332E),
    tertiary = BrandAmber,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFEBC7),
    onTertiaryContainer = Color(0xFF452B00),
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFDF9),
    surfaceContainer = Color(0xFFF6F1E8),
    surfaceContainerHigh = Color(0xFFEFE7DC),
    surfaceContainerHighest = Color(0xFFE8DED2),
    // Outlined fields use this token for supporting text on the app background.
    outline = Color(0xFF5B6069),
    outlineVariant = BrandLine,
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = StatusErrorContainer,
    onErrorContainer = OnStatusErrorContainer,
    inverseSurface = BrandInk,
    inverseOnSurface = BrandSand,
    inversePrimary = Color(0xFFFFB4A2),
    scrim = Color.Black
)

val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFFFB4A2),
    onPrimary = Color(0xFF5C190A),
    primaryContainer = Color(0xFF7A2A16),
    onPrimaryContainer = Color(0xFFFFDAD0),
    secondary = Color(0xFF4FD8C6),
    onSecondary = Color(0xFF003730),
    secondaryContainer = Color(0xFF0B4F47),
    onSecondaryContainer = Color(0xFFA9F5EA),
    tertiary = Color(0xFFFFC15E),
    onTertiary = Color(0xFF3D2600),
    tertiaryContainer = Color(0xFF5A3B00),
    onTertiaryContainer = Color(0xFFFFE0A6),
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = Color(0xFF2A2B35),
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFF080A12),
    surfaceContainerLow = Color(0xFF10141F),
    surfaceContainer = Color(0xFF151A26),
    surfaceContainerHigh = Color(0xFF1B2130),
    surfaceContainerHighest = Color(0xFF222939),
    outline = Color(0xFFB9AFA3),
    outlineVariant = Color(0xFF3A332C),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFF7F1E8),
    inverseOnSurface = Color(0xFF1B2130),
    inversePrimary = BrandCoral,
    scrim = Color.Black
)
