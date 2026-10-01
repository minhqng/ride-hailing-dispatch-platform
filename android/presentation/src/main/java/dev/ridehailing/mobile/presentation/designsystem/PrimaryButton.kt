package dev.ridehailing.mobile.presentation.designsystem

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Reusable high-emphasis application action button.
 *
 * Uses Material3 [Button] semantics, colors, and elevation without hardcoded branding.
 * Supports caller-provided label text, enabled/disabled state, and standard modifier.
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled
    ) {
        Text(text = text)
    }
}
