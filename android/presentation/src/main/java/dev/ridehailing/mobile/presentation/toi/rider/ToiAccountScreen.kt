package dev.ridehailing.mobile.presentation.toi.rider

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.components.InitialsAvatar
import dev.ridehailing.mobile.presentation.toi.ToiBottomNav
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoCatalog
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiInitialsAvatar
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill

@Composable
fun ToiAccountScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var notificationsEnabled by rememberSaveable { mutableStateOf(true) }
    var language by rememberSaveable { mutableStateOf("Tiếng Việt") }
    var showPaymentDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showLogoutDialog by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                modifier = Modifier
                    .size(44.dp)
                    .clickable { state.back() },
                shape = CircleShape,
                color = Color.White,
                shadowElevation = 5.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowBack,
                        contentDescription = "Quay lại",
                        tint = ToiBrand.Navy,
                        modifier = Modifier.size(21.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Tài khoản",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = ToiBrand.Navy
            ) {
                Row(
                    modifier = Modifier.padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ToiInitialsAvatar(
                        initials = "NA",
                        size = 62.dp
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 14.dp)
                    ) {
                        Text(
                            text = "Nguyễn An",
                            style = MaterialTheme.typography.titleLarge,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Hành khách · Hà Nội",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White.copy(alpha = 0.72f)
                        )
                        Text(
                            text = "nguyenan@toi.vn",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    ToiStatusPill(
                        text = "Hành khách",
                        icon = Icons.Rounded.Person,
                        tint = ToiBrand.TealBright
                    )
                }
            }

            AccountSectionLabel(text = "Chế độ demo")
            AccountCard {
                AccountRow(
                    icon = Icons.Rounded.DirectionsCar,
                    title = "Chuyển sang tài xế",
                    value = "Mở giao diện dành cho tài xế",
                    onClick = { state.switchToDriver() }
                )
                AccountDivider()
                AccountRow(
                    icon = Icons.Rounded.Home,
                    title = "Đặt lại phiên demo",
                    value = "Xoá chuyến đang chạy, giữ lịch sử",
                    onClick = { state.resetDemoSession() }
                )
            }

            AccountSectionLabel(text = "Tài khoản")
            AccountCard {
                AccountRow(
                    icon = Icons.Rounded.Payments,
                    title = "Phương thức thanh toán",
                    value = state.paymentMethod,
                    onClick = { showPaymentDialog = true }
                )
                AccountDivider()
                NotificationRow(
                    checked = notificationsEnabled,
                    onCheckedChange = { notificationsEnabled = it }
                )
                AccountDivider()
                AccountRow(
                    icon = Icons.Rounded.Language,
                    title = "Ngôn ngữ",
                    value = language,
                    onClick = { showLanguageDialog = true }
                )
            }

            AccountSectionLabel(text = "Hỗ trợ")
            AccountCard {
                AccountRow(
                    icon = Icons.Rounded.HelpOutline,
                    title = "Trợ giúp & hỗ trợ",
                    value = "Câu hỏi thường gặp, liên hệ TỚI",
                    onClick = {
                        state.showNotice("Đã gửi yêu cầu hỗ trợ. TỚI sẽ liên hệ bạn sớm.")
                    }
                )
                AccountDivider()
                AccountRow(
                    icon = Icons.Rounded.Person,
                    title = "Chính sách bảo mật",
                    value = "Cách TỚI xử lý dữ liệu của bạn",
                    onClick = {
                        state.showNotice("Dữ liệu trong bản demo chỉ dùng để thử nghiệm.")
                    }
                )
                AccountDivider()
                AccountRow(
                    icon = Icons.Rounded.Info,
                    title = "Về TỚI",
                    value = "Phiên bản 1.3.0 · Thông tin demo",
                    onClick = { state.navigate(ToiDemoScreen.About) }
                )
            }

            Spacer(modifier = Modifier.size(12.dp))

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                AccountRow(
                    icon = Icons.Rounded.Logout,
                    title = "Đăng xuất",
                    tint = MaterialTheme.colorScheme.error,
                    onClick = { showLogoutDialog = true }
                )
            }

            Text(
                text = "TỚI · Bản demo giao diện · 1.3.0",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 12.dp)
            )
            Text(
                text = "",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 2.dp, bottom = 20.dp)
            )
        }

        ToiBottomNav(
            selected = 3,
            onCenterAction = { state.riderPrimaryAction() },
            onSelect = { index ->
                when (index) {
                    0 -> state.navigate(ToiDemoScreen.RiderHome)
                    1 -> state.navigate(ToiDemoScreen.TripHistory)
                    2 -> state.navigate(ToiDemoScreen.Promotions)
                    else -> state.navigate(ToiDemoScreen.Account)
                }
            }
        )
    }

    if (showPaymentDialog) {
        AccountPaymentDialog(
            current = state.paymentMethod,
            onSelect = { method ->
                state.setPayment(method)
                showPaymentDialog = false
                state.showNotice("Đã chọn thanh toán: $method")
            },
            onDismiss = { showPaymentDialog = false }
        )
    }

    if (showLanguageDialog) {
        LanguageDialog(
            current = language,
            onSelect = { selected ->
                language = selected
                showLanguageDialog = false
                state.showNotice("Đã chọn ngôn ngữ: $selected")
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = {
                Text(
                    text = "Đăng xuất?",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Bạn có chắc muốn đăng xuất khỏi bản demo TỚI?"
                )
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text(
                        text = "Ở lại",
                        color = ToiBrand.Teal,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutDialog = false
                        state.showNotice("Đã đăng xuất khỏi bản demo.")
                        state.switchToRider()
                    }
                ) {
                    Text(
                        text = "Đăng xuất",
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        )
    }
}

@Composable
private fun AccountSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ToiBrand.Muted,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp)
    )
}

@Composable
private fun AccountCard(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(vertical = 4.dp)) {
            content()
        }
    }
}

@Composable
private fun AccountDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 60.dp, end = 14.dp),
        color = ToiBrand.Line.copy(alpha = 0.75f)
    )
}

@Composable
private fun AccountRow(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    tint: Color = ToiBrand.Teal,
    onClick: (() -> Unit)? = null
) {
    val clickModifier = onClick?.let { Modifier.clickable(onClick = it) } ?: Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .then(clickModifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AccountIconBadge(icon = icon, tint = tint)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Medium
            )
            if (value != null) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = ToiBrand.Muted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun NotificationRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AccountIconBadge(icon = Icons.Rounded.Notifications, tint = ToiBrand.Teal)
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                text = "Thông báo chuyến đi",
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "Cập nhật trạng thái chuyến và ưu đãi",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = ToiBrand.Teal,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = ToiBrand.Line
            )
        )
    }
}

@Composable
private fun AccountIconBadge(
    icon: ImageVector,
    tint: Color
) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .background(tint.copy(alpha = 0.12f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
private fun AccountPaymentDialog(
    current: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Phương thức thanh toán",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                ToiDemoCatalog.paymentMethods.forEach { method ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(method) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = method == current,
                            onClick = { onSelect(method) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = ToiBrand.Teal
                            )
                        )
                        Text(
                            text = method,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ToiBrand.Navy,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Đóng",
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}

@Composable
private fun LanguageDialog(
    current: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Ngôn ngữ",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column {
                listOf("Tiếng Việt", "English").forEach { option ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onSelect(option) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = option == current,
                            onClick = { onSelect(option) },
                            colors = RadioButtonDefaults.colors(
                                selectedColor = ToiBrand.Teal
                            )
                        )
                        Text(
                            text = option,
                            style = MaterialTheme.typography.bodyLarge,
                            color = ToiBrand.Navy,
                            modifier = Modifier.padding(start = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Đóng",
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}
