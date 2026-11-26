package dev.ridehailing.mobile.presentation.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Shape tokens: generous radii keep cards and sheets soft without turning
 * information-dense trip facts into pills.
 */
val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

/** Fully rounded treatment for status chips and segmented controls. */
val PillShape = RoundedCornerShape(percent = 50)

/** Standard card radius used by product surfaces. */
val CardShape = RoundedCornerShape(24.dp)

/** Primary action radius. */
val ActionShape = RoundedCornerShape(18.dp)
