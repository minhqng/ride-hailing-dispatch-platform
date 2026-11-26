package dev.ridehailing.mobile.presentation.navigation.production

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.designsystem.theme.OnStatusSuccessContainer
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccessContainer

// Production TỚI v2 palette shared by the shell and its new tab screens.
val ProductionGreen = Color(0xFF0F7A4A)
val ProductionGreenContainer = StatusSuccessContainer
val ProductionSand = Color(0xFFF7F4EF)
val ProductionInk = Color(0xFF0E1220)
val ProductionMuted = Color(0xFF6A6F78)
val ProductionLine = Color(0xFFE9E2DA)

/**
 * Production TỚI v2 light scheme for the shell-owned tab screens. Home and
 * history keep their existing scoped schemes; this one lets the new tabs share
 * one green/cream/ink surface instead of duplicating private copies.
 */
val ProductionToiColorScheme = LightColorScheme.copy(
    primary = ProductionGreen,
    onPrimary = Color.White,
    primaryContainer = ProductionGreenContainer,
    onPrimaryContainer = OnStatusSuccessContainer,
    secondary = ProductionGreen,
    onSecondary = Color.White,
    secondaryContainer = ProductionGreenContainer,
    onSecondaryContainer = OnStatusSuccessContainer,
    background = ProductionSand,
    onBackground = ProductionInk,
    surface = Color.White,
    onSurface = ProductionInk,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = Color(0xFF5B6069),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF4EFE8),
    surfaceContainerHigh = Color(0xFFEDE6DD),
    surfaceContainerHighest = Color(0xFFE6DED3),
    outline = ProductionMuted,
    outlineVariant = ProductionLine
)

/**
 * Shared production root shell. The bottom bar reserves its measured height,
 * so each tab screen renders in the remaining space. The bar itself owns the
 * navigation-bar inset; the content consumes that inset to avoid double
 * padding inside the existing screen scaffolds.
 */
@Composable
fun ProductionRootScaffold(
    tabs: List<ProductionTabSpec>,
    selected: ProductionTabSpec,
    onSelect: (ProductionTabSpec) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    MaterialTheme(colorScheme = ProductionToiColorScheme) {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            containerColor = ProductionSand,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                ProductionBottomBar(
                    tabs = tabs,
                    selectedSlot = selected.slot,
                    onSelect = onSelect
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(WindowInsets.navigationBars)
            ) {
                content()
            }
        }
    }
}
