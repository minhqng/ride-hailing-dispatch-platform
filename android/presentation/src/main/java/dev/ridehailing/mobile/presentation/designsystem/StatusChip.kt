package dev.ridehailing.mobile.presentation.designsystem

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import dev.ridehailing.mobile.presentation.theme.Spacing

/**
 * Visual presentation style for [StatusChip].
 *
 * Presentation-only styling tokens that callers can map from feature state.
 * Does not encode any business entities or domain state machines.
 */
enum class StatusChipStyle {
    Neutral,
    Info,
    Success,
    Warning,
    Error
}

/**
 * Reusable visual indicator displaying a short status label.
 *
 * Pure presentation component. Encodes no Driver or Trip state machines.
 * Style and text are provided directly by the caller.
 */
@Composable
fun StatusChip(
    label: String,
    modifier: Modifier = Modifier,
    style: StatusChipStyle = StatusChipStyle.Neutral
) {
    val (containerColor, contentColor) = when (style) {
        StatusChipStyle.Neutral -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        StatusChipStyle.Info -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        StatusChipStyle.Success -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        StatusChipStyle.Warning -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        StatusChipStyle.Error -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }

    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(
                horizontal = Spacing.small,
                vertical = Spacing.extraSmall
            )
        )
    }
}
