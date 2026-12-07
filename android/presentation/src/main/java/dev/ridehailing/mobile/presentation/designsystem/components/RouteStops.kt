package dev.ridehailing.mobile.presentation.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Route summary with a visual connector. Used by booking, matching, active
 * trip and driver offer surfaces. [stopLabel]/[stopValue] render one optional
 * ordered intermediate stop between pickup and dropoff; when absent the layout
 * is the original two-stop summary.
 */
@Composable
fun RouteStops(
    pickupLabel: String,
    pickupValue: String,
    dropoffLabel: String,
    dropoffValue: String,
    stopLabel: String? = null,
    stopValue: String? = null,
    modifier: Modifier = Modifier
) {
    val hasStop = stopLabel != null && stopValue != null
    Row(modifier = modifier.fillMaxWidth()) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = 5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(MaterialTheme.colorScheme.secondary, CircleShape)
            )
            Box(
                modifier = Modifier
                    .width(2.dp)
                    .height(if (hasStop) 22.dp else 30.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
            if (hasStop) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(MaterialTheme.colorScheme.tertiary, CircleShape)
                )
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(22.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            RouteStopText(label = pickupLabel, value = pickupValue)
            if (hasStop) {
                RouteStopText(label = stopLabel!!, value = stopValue!!)
            }
            RouteStopText(label = dropoffLabel, value = dropoffValue)
        }
    }
}

@Composable
private fun RouteStopText(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
