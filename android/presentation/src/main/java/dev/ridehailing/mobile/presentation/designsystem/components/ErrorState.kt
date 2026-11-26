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
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Centered error state presentation with an accessible alert live region and
 * retry action.
 */
@Composable
fun ErrorState(
    message: String,
    modifier: Modifier = Modifier,
    title: String = "Something went wrong",
    retryText: String? = "Retry",
    onRetryClick: (() -> Unit)? = null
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
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer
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
            if (retryText != null && onRetryClick != null) {
                Box(modifier = Modifier.fillMaxWidth(0.72f)) {
                    PrimaryButton(
                        text = retryText,
                        onClick = onRetryClick,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
