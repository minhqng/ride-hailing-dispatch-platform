package dev.ridehailing.mobile.presentation.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Brand palette for Ride-Hailing Mobile.
// Navy carries authority and trust; teal carries motion and confirmation.
val BrandNavy = Color(0xFF0B3B66)
val BrandNavyDeep = Color(0xFF071B31)
val BrandTeal = Color(0xFF0E8F82)
val BrandTealBright = Color(0xFF2DD4BF)
val BrandMint = Color(0xFFD6F7F0)
val BrandSand = Color(0xFFF4F7FB)
val BrandAmber = Color(0xFFA15C00)

// Backwards-compatible aliases used by existing screens.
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
val LightSurface = Color(0xFFFFFFFF)
val LightOnSurface = Color(0xFF0A1B2C)
val LightOnSurfaceVariant = Color(0xFF44576A)

val DarkBackground = Color(0xFF07111C)
val DarkSurface = Color(0xFF0C1A27)
val DarkOnSurface = Color(0xFFE6EEF6)
val DarkOnSurfaceVariant = Color(0xFFC2D2E2)

val LightColorScheme = lightColorScheme(
    primary = BrandNavy,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E7FA),
    onPrimaryContainer = Color(0xFF07223D),
    secondary = BrandTeal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC9F2EA),
    onSecondaryContainer = Color(0xFF03332E),
    tertiary = BrandAmber,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFEBC7),
    onTertiaryContainer = Color(0xFF452B00),
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = Color(0xFFE3EBF4),
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBFDFF),
    surfaceContainer = Color(0xFFF0F5FA),
    surfaceContainerHigh = Color(0xFFE9F0F7),
    surfaceContainerHighest = Color(0xFFE1EAF3),
    // Outlined fields use this token for supporting text on the app background.
    outline = Color(0xFF526476),
    outlineVariant = Color(0xFFC6D4E2),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = StatusErrorContainer,
    onErrorContainer = OnStatusErrorContainer,
    inverseSurface = Color(0xFF1B2B3A),
    inverseOnSurface = Color(0xFFECF2F8),
    inversePrimary = Color(0xFF8EC5FF),
    scrim = Color.Black
)

val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF8EC5FF),
    onPrimary = Color(0xFF002F55),
    primaryContainer = Color(0xFF174B78),
    onPrimaryContainer = Color(0xFFD6E8FF),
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
    surfaceVariant = Color(0xFF1B2B3B),
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFF050D16),
    surfaceContainerLow = Color(0xFF0A1622),
    surfaceContainer = Color(0xFF101F2E),
    surfaceContainerHigh = Color(0xFF162838),
    surfaceContainerHighest = Color(0xFF1C3042),
    outline = Color(0xFF9DB0C3),
    outlineVariant = Color(0xFF2C4055),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFE6EEF6),
    inverseOnSurface = Color(0xFF1B2B3A),
    inversePrimary = BrandNavy,
    scrim = Color.Black
)
