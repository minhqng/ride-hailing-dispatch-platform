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
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoral
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralAction
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralInk
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandInk
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandLine
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandMuted
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandPeach
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandSand
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandSurface
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandTeal
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme

// Production TỚI palette shared by the shell and its new tab screens.
/** Vivid coral: decorative accent only (raised action icon, dots, borders). */
val ProductionCoral = BrandCoral
/** Deep coral: the container for white label text, 5.54:1 against white. */
val ProductionCoralAction = BrandCoralAction
val ProductionCoralInk = BrandCoralInk
val ProductionPeach = BrandPeach
val ProductionSand = BrandSand
val ProductionInk = BrandInk
val ProductionMuted = BrandMuted
val ProductionLine = BrandLine
val ProductionShellSurface = BrandSurface
val ProductionTeal = BrandTeal

/**
 * Rider shell accent from the original TỚI palette. The alias is kept for the
 * navigation graphs that already pass a per-shell accent.
 */
val ProductionRiderOrange = ProductionCoral
val ProductionRiderOrangeContainer = ProductionPeach

/**
 * Legacy names retained for the shell-owned tab screens. Their values now point
 * at the old-TỚI coral so those screens inherit the warm brand without any
 * screen-file changes.
 */
val ProductionGreen = ProductionCoral
val ProductionGreenContainer = ProductionPeach

/**
 * Production TỚI light scheme for the shell-owned tab screens. Home and history
 * keep their existing scoped schemes; this one lets the new tabs share the
 * sand, cream, navy and coral palette instead of duplicating private copies.
 */
val ProductionToiColorScheme = LightColorScheme.copy(
    // Filled actions carry white label text (labelLarge on PrimaryButton), so
    // this role takes the 5.54:1 action coral instead of the 3.10:1 vivid one.
    primary = ProductionCoralAction,
    onPrimary = Color.White,
    primaryContainer = ProductionPeach,
    onPrimaryContainer = Color(0xFF4A1206),
    secondary = ProductionTeal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFC9F2EA),
    onSecondaryContainer = Color(0xFF03332E),
    background = ProductionSand,
    onBackground = ProductionInk,
    surface = ProductionShellSurface,
    onSurface = ProductionInk,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = Color(0xFF5B6069),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFDF9),
    surfaceContainer = Color(0xFFF6F1E8),
    surfaceContainerHigh = Color(0xFFEFE7DC),
    surfaceContainerHighest = Color(0xFFE8DED2),
    outline = Color(0xFF5B6069),
    outlineVariant = ProductionLine,
    inverseSurface = ProductionInk,
    inverseOnSurface = ProductionSand,
    inversePrimary = Color(0xFFFFB4A2)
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
    accent: Color = ProductionCoral,
    accentContainer: Color = ProductionPeach,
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
                    accent = accent,
                    accentContainer = accentContainer,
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
