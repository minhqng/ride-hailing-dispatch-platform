package dev.ridehailing.mobile.presentation.toi

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Shared production chrome for Rider and Driver active-trip screens.
 *
 * The visual language mirrors the old TỚI active-trip sheet: a dark live pill
 * over the map, circular map controls, a rounded white collapsible sheet,
 * a four-step progress rail, stop rows and a payment row. Every value passed in
 * is already server-derived; these components never fabricate identity.
 */

@Composable
fun ToiTripBackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The 44dp visual keeps its size; the surrounding box reserves the 48dp
    // Material minimum touch target so the control is reachable but the map
    // chrome layout does not move.
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(44.dp),
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.96f),
            shadowElevation = 5.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.ArrowBack,
                    contentDescription = "Quay lại",
                    tint = ToiBrand.Navy,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
    }
}

/** Dark live-trip pill: status line plus a factual ETA/pickup/dropoff detail. */
@Composable
fun ToiTripStatusPill(
    status: String,
    detail: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Rounded.DirectionsCar,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = ToiBrand.Navy,
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 14.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .background(ToiBrand.TealBright.copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = ToiBrand.TealBright,
                    modifier = Modifier.size(17.dp),
                )
            }
            Column(
                modifier = Modifier
                    .padding(start = 9.dp)
                    .widthIn(max = 200.dp),
            ) {
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.62f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(ToiBrand.TealBright, CircleShape),
            )
        }
    }
}

@Composable
fun ToiTripRecenterButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 46dp visual, 48dp reserved touch target (see ToiTripBackButton).
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.size(46.dp),
            shape = CircleShape,
            color = Color.White,
            shadowElevation = 6.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = "Căn giữa bản đồ",
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

/**
 * Rounded white bottom sheet with scrollable content.
 *
 * The sheet is [ToiSheet]: its height follows a continuous drag between the
 * collapsed peek and its content height, and the map in the same Column grows
 * with `Modifier.weight(1f)` while it moves. The visible body also adds the IME
 * inset inside the scroll so the PIN card and its field can be scrolled above an
 * open keyboard (same contract as PickupPinEntry's own imePadding).
 */
@Composable
fun ToiTripSheet(
    state: ToiSheetState,
    peekHeight: Dp,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
    resetKey: Any? = null,
    dragEnabled: Boolean = true,
    showHandle: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Centered ≤600dp column keeps the sheet readable on tablets while the map
    // stays full-bleed behind it.
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        ToiSheet(
            state = state,
            peekHeight = peekHeight,
            maxHeight = maxHeight,
            modifier = Modifier.widthIn(max = 600.dp),
            dragEnabled = dragEnabled,
            showHandle = showHandle,
            resetKey = resetKey,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 18.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
fun ToiTripHeadline(
    headline: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = headline,
            style = MaterialTheme.typography.titleLarge,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * Four-step progress rail driven exclusively by the canonical trip state:
 * Đón khách → Đã đến → Đang đi → Hoàn thành.
 */
@Composable
fun ToiTripProgressRail(
    currentStep: Int,
    modifier: Modifier = Modifier,
) {
    val labels = listOf("Đón khách", "Đã đến", "Đang đi", "Hoàn thành")
    val step = currentStep.coerceIn(0, labels.lastIndex)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .semantics { contentDescription = "Tiến trình chuyến: bước ${step + 1} trên 4" },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, _ ->
                Box(
                    modifier = Modifier
                        .size(if (index <= step) 13.dp else 10.dp)
                        .background(
                            color = if (index <= step) ToiBrand.Teal else ToiBrand.Line,
                            shape = CircleShape,
                        ),
                )
                if (index < labels.lastIndex) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .background(
                                color = if (index < step) ToiBrand.Teal else ToiBrand.Line,
                                shape = CircleShape,
                            ),
                    )
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
        ) {
            labels.forEachIndexed { index, label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (index <= step) ToiBrand.Navy else ToiBrand.Muted,
                    fontWeight = if (index == step) FontWeight.Bold else FontWeight.Normal,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
fun ToiTripStops(
    pickupValue: String,
    dropoffValue: String,
    modifier: Modifier = Modifier,
    /** Ordered intermediate stops from the Trip payload; empty when none. */
    stopValues: List<String> = emptyList(),
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = ToiBrand.Sand,
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
            ToiTripStopRow(
                label = "Điểm đón",
                value = pickupValue,
                dotColor = ToiBrand.Teal,
            )
            stopValues.forEachIndexed { index, value ->
                ToiTripStopDivider()
                ToiTripStopRow(
                    label = if (stopValues.size > 1) {
                        "Điểm dừng ${index + 1}"
                    } else {
                        "Điểm dừng"
                    },
                    value = value,
                    dotColor = ToiBrand.Coral,
                )
            }
            ToiTripStopDivider()
            ToiTripStopRow(
                label = "Điểm trả",
                value = dropoffValue,
                dotColor = ToiBrand.Navy,
            )
        }
    }
}

@Composable
private fun ToiTripStopDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 18.dp)
            .height(1.dp)
            .background(ToiBrand.Line),
    )
}

@Composable
private fun ToiTripStopRow(
    label: String,
    value: String,
    dotColor: Color,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(Color.White, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .background(dotColor, CircleShape),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
            )
            if (!value.equals(label, ignoreCase = true)) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
fun ToiTripPaymentRow(
    methodLabel: String,
    fareLabel: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(ToiBrand.Mint, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Payments,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 10.dp),
        ) {
            Text(
                text = "Thanh toán",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
            )
            Text(
                text = methodLabel,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Medium,
            )
        }
        Text(
            text = fareLabel,
            style = MaterialTheme.typography.titleMedium,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** TỚI hotline used by both rider and driver in-trip contact actions. */
const val TOI_HOTLINE_NUMBER = "19001234"

/**
 * Opens the system dialer on the TỚI hotline. ACTION_DIAL needs no CALL_PHONE
 * permission and never places the call by itself. Returns false when the
 * device has no dialer; callers keep the screen usable in that case.
 */
fun dialToiHotline(context: Context): Boolean {
    val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$TOI_HOTLINE_NUMBER"))
    return try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

/**
 * Contact pill used by both the Rider driver card and the Driver customer
 * card. Enabling it dials the TỚI hotline; rider/driver phone numbers are
 * never exposed.
 */
@Composable
fun ToiTripContactPill(
    icon: ImageVector,
    text: String,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
) {
    val contentColor = if (enabled) ToiBrand.Teal else ToiBrand.Muted
    // The pill visual keeps its compact heightIn(min = 38.dp) so text can
    // scale without clipping; the surrounding box reserves the 48dp Material
    // minimum touch target.
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .let {
                if (enabled) {
                    it.clickable(role = Role.Button, onClick = onClick)
                } else {
                    it
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 38.dp),
            shape = CircleShape,
            color = if (enabled) ToiBrand.Mint else ToiBrand.Sand,
            contentColor = contentColor,
            border = BorderStroke(
                1.dp,
                if (enabled) ToiBrand.Teal.copy(alpha = 0.28f) else ToiBrand.Line,
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(17.dp),
                )
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
fun ToiTripInfoNote(
    text: String,
    modifier: Modifier = Modifier,
    tone: Color = ToiBrand.Muted,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tone,
        modifier = modifier.fillMaxWidth(),
    )
}
