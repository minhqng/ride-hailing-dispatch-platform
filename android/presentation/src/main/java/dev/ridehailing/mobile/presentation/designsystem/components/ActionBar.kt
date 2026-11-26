package dev.ridehailing.mobile.presentation.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Sticky bottom action container. Callers own the safe-drawing padding from
 * [AppScaffold]; this only supplies the product surface, elevation and gutters.
 */
@Composable
fun ActionBar(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
        shadowElevation = 16.dp
    ) {
        Column(
            modifier = Modifier.padding(
                horizontal = Spacing.screenHorizontal,
                vertical = 12.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}
