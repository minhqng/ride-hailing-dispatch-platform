package dev.ridehailing.mobile.presentation.designsystem.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// Semantic color palette for Ride-Hailing Mobile
val PrimaryBlue = Color(0xFF1E56A0)
val PrimaryBlueDark = Color(0xFF163172)
val AccentBlue = Color(0xFF007BFF)

val StatusSuccess = Color(0xFF2E7D32)
val StatusWarning = Color(0xFFED6C02)
val StatusError = Color(0xFFD32F2F)
val StatusNeutral = Color(0xFF757575)

val LightBackground = Color(0xFFF6F8FB)
val LightSurface = Color(0xFFFFFFFF)
val LightOnSurface = Color(0xFF1A1C1E)
val LightOnSurfaceVariant = Color(0xFF44474E)

val DarkBackground = Color(0xFF111318)
val DarkSurface = Color(0xFF1A1C20)
val DarkOnSurface = Color(0xFFE2E2E6)
val DarkOnSurfaceVariant = Color(0xFFC4C6D0)

val LightColorScheme = lightColorScheme(
    primary = PrimaryBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF001B3E),
    secondary = AccentBlue,
    onSecondary = Color.White,
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = Color(0xFFE1E2EC),
    onSurfaceVariant = LightOnSurfaceVariant,
    // Outlined fields use this token for supporting text on the app background.
    outline = Color(0xFF5F6368),
    error = StatusError,
    onError = Color.White
)

val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFA8C8FF),
    onPrimary = Color(0xFF003062),
    primaryContainer = PrimaryBlueDark,
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFF9ECAFF),
    onSecondary = Color(0xFF003258),
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = Color(0xFF44474F),
    onSurfaceVariant = DarkOnSurfaceVariant,
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005)
)
