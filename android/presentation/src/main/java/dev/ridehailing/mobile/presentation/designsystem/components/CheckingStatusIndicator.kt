package dev.ridehailing.mobile.presentation.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Reusable indicator for an asynchronous status check / reconnection (D-W02-06).
 */
@Composable
fun CheckingStatusIndicator(
    modifier: Modifier = Modifier,
    statusText: String = "Đang kiểm tra trạng thái."
) {
    Row(
        modifier = modifier
            .padding(Spacing.medium)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        CircularProgressIndicator(
            modifier = Modifier
                .size(18.dp)
                .clearAndSetSemantics {},
            strokeWidth = 2.dp,
            color = MaterialTheme.colorScheme.secondary
        )
        Text(
            text = statusText,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Spacing.small)
        )
    }
}
