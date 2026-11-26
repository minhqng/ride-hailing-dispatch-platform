package dev.ridehailing.mobile.presentation.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Reusable component for displaying state conflicts requiring authoritative
 * refresh (D-W02-06, RHI-010).
 */
@Composable
fun ConflictStateView(
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "State Conflict Detected",
    message: String = "The displayed trip state has been updated on the server. Please refresh to fetch the latest state.",
    refreshButtonText: String = "Refresh State"
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        // Embedded panels inherit their parent's scrolling instead of nesting
        // an unbounded scroll container.
        val scrollModifier = if (constraints.hasBoundedHeight) {
            Modifier.verticalScroll(rememberScrollState())
        } else Modifier
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(scrollModifier)
                .padding(Spacing.large)
                .semantics { liveRegion = LiveRegionMode.Assertive },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            StateBadge(
                symbol = "!",
                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(top = Spacing.medium)
                    .semantics { heading() }
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.small, bottom = Spacing.large)
            )
            Box(modifier = Modifier.fillMaxWidth(0.72f)) {
                PrimaryButton(
                    text = refreshButtonText,
                    onClick = onRefresh,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}
