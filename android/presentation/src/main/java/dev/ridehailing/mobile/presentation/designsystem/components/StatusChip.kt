package dev.ridehailing.mobile.presentation.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusError
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusNeutral
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusSuccess
import dev.ridehailing.mobile.presentation.designsystem.theme.StatusWarning
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

enum class StatusStyle {
    SUCCESS,
    WARNING,
    ERROR,
    NEUTRAL
}

/**
 * Compact status chip displaying both an indicator and descriptive text.
 * Ensures state is communicated through visible text rather than color alone.
 */
@Composable
fun StatusChip(
    label: String,
    style: StatusStyle = StatusStyle.NEUTRAL,
    modifier: Modifier = Modifier
) {
    val indicatorColor: Color = when (style) {
        StatusStyle.SUCCESS -> StatusSuccess
        StatusStyle.WARNING -> StatusWarning
        StatusStyle.ERROR -> StatusError
        StatusStyle.NEUTRAL -> StatusNeutral
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.small, vertical = Spacing.extraSmall),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(color = indicatorColor, shape = CircleShape)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(start = Spacing.small)
            )
        }
    }
}
