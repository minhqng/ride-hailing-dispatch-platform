package dev.ridehailing.mobile.presentation.toi

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ridehailing.mobile.presentation.designsystem.components.InitialsAvatar

/** Rounded top bar used over the map. */
@Composable
fun ToiTopBar(
    location: String = "TP. Hà Nội",
    modifier: Modifier = Modifier,
    onLocationClick: () -> Unit = {},
    onAvatarClick: () -> Unit = {}
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            color = Color.White.copy(alpha = 0.94f),
            shape = RoundedCornerShape(22.dp),
            shadowElevation = 6.dp
        ) {
            Box(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                ToiWordmark(markSize = 28.dp)
            }
        }
        Spacer(modifier = Modifier.weight(1f))
        Surface(
            modifier = Modifier.clickable(onClick = onLocationClick),
            color = Color.White.copy(alpha = 0.94f),
            shape = CircleShape,
            shadowElevation = 4.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.Place,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = location,
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Navy,
                    modifier = Modifier.padding(start = 4.dp)
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = ToiBrand.Muted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Surface(
            modifier = Modifier
                .size(48.dp)
                .clickable(role = Role.Button, onClick = onAvatarClick),
            shape = CircleShape,
            color = ToiBrand.Navy,
            shadowElevation = 4.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = "A",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun ToiSearchBar(
    modifier: Modifier = Modifier,
    placeholder: String = "Bạn muốn đi đâu?",
    onClick: () -> Unit = {}
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        shadowElevation = 10.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(21.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = placeholder,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = ToiBrand.Navy
                )
                Text(
                    text = "Đặt xe nhanh, tài xế đón trong vài phút",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
            Icon(
                imageVector = Icons.Rounded.ArrowForward,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun ToiSheet(
    modifier: Modifier = Modifier,
    collapsedState: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    content: @Composable () -> Unit
) {
    Surface(
        // Centered ≤600dp column keeps the sheet readable on tablets while the
        // map stays full-bleed behind it.
        modifier = modifier
            .widthIn(max = 600.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        color = Color.White,
        shadowElevation = 28.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 20.dp)) {
            DemoSheetToggle(collapsedState.value) { collapsedState.value = it }
            if (!collapsedState.value) content()
        }
    }
}

@Composable
fun ToiBottomNav(
    selected: Int,
    driver: Boolean = false,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit = {},
    onCenterAction: () -> Unit = {}
) {
    val items = if (driver) {
        listOf(
            "Tổng quan" to Icons.Rounded.Home,
            "Chuyến" to Icons.Rounded.LocalTaxi,
            "Thu nhập" to Icons.Rounded.Payments,
            "Tài khoản" to Icons.Rounded.Person
        )
    } else {
        listOf(
            "Trang chủ" to Icons.Rounded.Home,
            "Chuyến đi" to Icons.Rounded.ReceiptLong,
            "Ưu đãi" to Icons.Rounded.Notifications,
            "Tài khoản" to Icons.Rounded.Person
        )
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Color.White,
        shadowElevation = 18.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(start = 6.dp, top = 5.dp, end = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToiNavTab(
                item = items[0],
                selected = selected == 0,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(0) }
            )
            ToiNavTab(
                item = items[1],
                selected = selected == 1,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(1) }
            )
            Column(
                modifier = Modifier.weight(1.15f),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val scale by animateFloatAsState(
                    targetValue = if (pressed) 0.9f else 1f,
                    animationSpec = spring(dampingRatio = 0.55f, stiffness = 700f),
                    label = "centerActionScale",
                )
                Surface(
                    modifier = Modifier
                        .size(50.dp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                        }
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            onClick = onCenterAction,
                        ),
                    shape = CircleShape,
                    color = ToiBrand.Teal,
                    shadowElevation = 10.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (driver) Icons.Rounded.Search else Icons.Rounded.LocalTaxi,
                            contentDescription = if (driver) "Tìm khách" else "Đặt xe",
                            tint = Color.White,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                }
                Text(
                    text = if (driver) "Tìm khách" else "Đặt xe",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            ToiNavTab(
                item = items[2],
                selected = selected == 2,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(2) }
            )
            ToiNavTab(
                item = items[3],
                selected = selected == 3,
                modifier = Modifier.weight(1f),
                onClick = { onSelect(3) }
            )
        }
    }
}

@Composable
private fun ToiNavTab(
    item: Pair<String, ImageVector>,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .background(
                    color = if (selected) ToiBrand.Mint else Color.Transparent,
                    shape = RoundedCornerShape(12.dp)
                )
                .padding(horizontal = 14.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = item.second,
                contentDescription = item.first,
                tint = if (selected) ToiBrand.Teal else ToiBrand.Muted,
                modifier = Modifier.size(21.dp)
            )
        }
        Text(
            text = item.first,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) ToiBrand.Teal else ToiBrand.Muted,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

/**
 * Service-tier tile.
 *
 * [onClick] is nullable on purpose: a host that cannot honour a tier selection
 * passes `null` and the tile renders as **information**, with no ripple, no
 * clickable role and no selected ring — an affordance that cannot work must not
 * look tappable. Only hosts that own a real tier authority (the demo harness)
 * pass a callback and get the interactive/selected styling.
 */
@Composable
fun ToiServiceCard(
    icon: ImageVector,
    title: String,
    price: String,
    eta: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val interactive = onClick != null
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClick = onClick)
                } else {
                    Modifier
                }
            ),
        shape = RoundedCornerShape(18.dp),
        color = if (selected) ToiBrand.Mint.copy(alpha = 0.72f) else Color.White,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) ToiBrand.Teal else ToiBrand.Line
        )
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = if (selected) ToiBrand.Teal else ToiBrand.Sand,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) Color.White else ToiBrand.Navy,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 8.dp)
            )
            if (price.isNotBlank()) {
                Text(
                    text = price,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (interactive) ToiBrand.Navy else ToiBrand.Muted,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            if (eta.isNotBlank()) {
                Text(
                    text = eta,
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
        }
    }
}

@Composable
fun ToiPromoCard(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(ToiBrand.Navy, ToiBrand.Teal)
                )
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ƯU ĐÃI HÔM NAY",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.75f),
                    letterSpacing = 1.2.sp
                )
                Text(
                    text = "Giảm 20% chuyến đầu tiên",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    text = "Áp dụng cho Xe máy và Ô tô",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .background(Color.White.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocalOffer,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
fun ToiPlaceRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {}
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(ToiBrand.Sand, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
        Icon(
            imageVector = Icons.Rounded.ArrowForward,
            contentDescription = null,
            tint = ToiBrand.Muted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun ToiStatusPill(
    text: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = tint.copy(alpha = 0.13f),
        contentColor = tint
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = tint,
                modifier = Modifier.padding(start = 6.dp)
            )
        }
    }
}

@Composable
fun ToiMapControls(
    modifier: Modifier = Modifier,
    onRecenter: () -> Unit = {}
) {
    Surface(
        modifier = modifier
            .size(48.dp)
            // Role.Button + the description on the touch target make the whole
            // 48 dp circle a named control; the icon below is decorative.
            .clickable(role = Role.Button, onClick = onRecenter)
            .semantics { contentDescription = "Về vị trí hiện tại" },
        shape = CircleShape,
        color = Color.White,
        shadowElevation = 6.dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.MyLocation,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
fun ToiInitialsAvatar(
    initials: String,
    size: Dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(size)
            .background(ToiBrand.Mint, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = initials,
            color = ToiBrand.Teal,
            fontSize = (size.value * 0.3f).sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
fun ToiDriverCard(
    name: String,
    initials: String,
    rating: String,
    car: String,
    plate: String,
    modifier: Modifier = Modifier,
    onCall: () -> Unit = {},
    onChat: () -> Unit = {}
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToiInitialsAvatar(initials = initials, size = 54.dp)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.titleMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = ToiBrand.Amber,
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .size(15.dp)
                    )
                    Text(
                        text = rating,
                        style = MaterialTheme.typography.labelMedium,
                        color = ToiBrand.Navy,
                        modifier = Modifier.padding(start = 2.dp)
                    )
                }
                Text(
                    text = car,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 1.dp)
                )
                Text(
                    text = plate,
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 1.dp)
                )
            }
            ToiIconAction(
                icon = Icons.Rounded.Phone,
                label = "Gọi tài xế",
                onClick = onCall
            )
            Spacer(modifier = Modifier.width(8.dp))
            ToiIconAction(
                icon = Icons.Rounded.ChatBubble,
                label = "Nhắn tài xế",
                onClick = onChat
            )
        }
    }
}

@Composable
private fun ToiIconAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .size(48.dp)
            .clickable(role = Role.Button, onClick = onClick),
        shape = CircleShape,
        color = ToiBrand.Mint,
        border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.25f))
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
fun ToiTripProgress(
    currentStep: Int,
    modifier: Modifier = Modifier
) {
    val labels = listOf("Đón khách", "Đã đón", "Đang đi", "Hoàn thành")
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            labels.forEachIndexed { index, _ ->
                Box(
                    modifier = Modifier
                        .size(if (index <= currentStep) 12.dp else 10.dp)
                        .background(
                            color = if (index <= currentStep) ToiBrand.Teal else ToiBrand.Line,
                            shape = CircleShape
                        )
                )
                if (index < labels.lastIndex) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp)
                            .background(
                                color = if (index < currentStep) ToiBrand.Teal else ToiBrand.Line,
                                shape = CircleShape
                            )
                    )
                }
            }
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            labels.forEach { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
fun ToiInfoChip(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = ToiBrand.Sand
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Navy,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

/**
 * Tap-only sheet toggle for the offline demo harness (not reachable from the
 * production navigation). The production sheets use ToiSheet's continuous drag;
 * this keeps the demo affordance honest instead of exposing an inert handle.
 */
@Composable
private fun DemoSheetToggle(collapsed: Boolean, onCollapsedChange: (Boolean) -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics {
                contentDescription = if (collapsed) "Mở rộng bảng" else "Thu gọn bảng"
                stateDescription = if (collapsed) "Bảng đang thu gọn" else "Bảng đang mở rộng"
            }
            .clickable(role = Role.Button) {
                onCollapsedChange(!collapsed)
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(width = 42.dp, height = 4.dp)
                .background(ToiBrand.Line, CircleShape)
        )
    }
}
