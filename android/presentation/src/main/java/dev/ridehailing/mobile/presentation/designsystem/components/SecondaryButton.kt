package dev.ridehailing.mobile.presentation.designsystem.components

import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Secondary action button for the design system (W07 N18/D8).
 * Same 48dp minimum touch target and disabled-state semantics as
 * [PrimaryButton], rendered as an outlined lower-emphasis action.
 *
 * Disabled content uses the full-opacity onSurfaceVariant token. The Material 3
 * default (onSurfaceVariant at 38% alpha) composites to ~1.93:1 on the light
 * background and fails the strict text-contrast gate; the disabled affordance
 * stays expressed by the de-emphasised outline instead of unreadable text.
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp),
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.primary,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge
        )
    }
}
