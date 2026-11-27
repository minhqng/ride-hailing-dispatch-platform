package dev.ridehailing.mobile.presentation.navigation.production

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Shared production TỚI bottom navigation: five slots with a raised coral
 * action, a cream surface and a soft-peach selected pill. The same component
 * serves Rider and Driver roots; callers may override the action accent.
 */
@Composable
fun ProductionBottomBar(
    tabs: List<ProductionTabSpec>,
    selectedSlot: Int,
    modifier: Modifier = Modifier,
    accent: Color = ProductionCoral,
    accentContainer: Color = ProductionPeach,
    onSelect: (ProductionTabSpec) -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = ProductionShellSurface,
        shadowElevation = 18.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 6.dp, top = 5.dp, end = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.sortedBy { it.slot }.forEach { tab ->
                if (tab.slot == ProductionCenterSlot) {
                    ProductionCenterAction(
                        label = tab.label,
                        icon = iconFor(tab),
                        selected = selectedSlot == tab.slot,
                        accent = accent,
                        modifier = Modifier.weight(1.15f),
                        onClick = { onSelect(tab) }
                    )
                } else {
                    ProductionNavTab(
                        label = tab.label,
                        icon = iconFor(tab),
                        selected = selectedSlot == tab.slot,
                        accentContainer = accentContainer,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelect(tab) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ProductionNavTab(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    accentContainer: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    // The deep coral keeps the 11sp labels above the 4.5:1 contrast bar on both
    // the cream bar surface and the soft-peach selected pill.
    val activeColor = ProductionCoralInk
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .background(
                    color = if (selected) accentContainer else Color.Transparent,
                    shape = RoundedCornerShape(percent = 50)
                )
                .padding(horizontal = 14.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) activeColor else ProductionMuted,
                modifier = Modifier.size(21.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) activeColor else ProductionInk,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun ProductionCenterAction(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            modifier = Modifier
                .size(50.dp)
                .clickable(role = Role.Button, onClick = onClick),
            shape = CircleShape,
            color = accent,
            contentColor = Color.White,
            shadowElevation = 10.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = ProductionCoralInk,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

private fun iconFor(tab: ProductionTabSpec): ImageVector = when (tab) {
    is RiderTab -> when (tab) {
        RiderTab.HOME -> Icons.Rounded.Home
        RiderTab.TRIPS -> Icons.AutoMirrored.Rounded.ReceiptLong
        RiderTab.BOOKING -> Icons.Rounded.LocalTaxi
        RiderTab.PROMOTIONS -> Icons.Rounded.LocalOffer
        RiderTab.ACCOUNT -> Icons.Rounded.Person
    }
    is DriverTab -> when (tab) {
        DriverTab.HOME -> Icons.Rounded.Home
        DriverTab.TRIPS -> Icons.Rounded.LocalTaxi
        DriverTab.FIND_RIDER -> Icons.Rounded.Search
        DriverTab.INCOME -> Icons.Rounded.Payments
        DriverTab.ACCOUNT -> Icons.Rounded.Person
    }
    else -> Icons.Rounded.Home
}
