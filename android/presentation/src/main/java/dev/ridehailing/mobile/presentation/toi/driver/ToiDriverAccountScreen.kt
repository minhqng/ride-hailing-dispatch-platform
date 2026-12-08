package dev.ridehailing.mobile.presentation.toi.driver

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiBottomNav
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill

private val AccountDanger = Color(0xFFB3261E)
private val AccountLanguages = listOf("Tiếng Việt", "English")

@Composable
fun ToiDriverAccountScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    var tripNotifications by rememberSaveable { mutableStateOf(true) }
    var language by rememberSaveable { mutableStateOf(AccountLanguages.first()) }
    var showLanguageDialog by rememberSaveable { mutableStateOf(false) }
    var showLogoutDialog by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        AccountHeader(onBack = { state.back() })
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(14.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.linearGradient(
                            colors = listOf(ToiBrand.Navy, ToiBrand.NavySoft)
                        ),
                        shape = RoundedCornerShape(24.dp)
                    )
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .background(ToiBrand.Mint, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "NM",
                                style = MaterialTheme.typography.headlineSmall,
                                color = ToiBrand.Navy,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(start = 14.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = ToiDemoData.DRIVER_NAME,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = ToiBrand.Amber,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = String.format(java.util.Locale.US, "%.1f", state.driverRating),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = Color.White,
                                    modifier = Modifier.padding(start = 2.dp)
                                )
                            }
                            Text(
                                text = "${ToiDemoData.CAR} · ${ToiDemoData.PLATE}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.75f)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            ToiStatusPill(
                                text = if (state.driverOnline) "Đang trực tuyến" else "Ngoại tuyến",
                                icon = Icons.Rounded.RadioButtonChecked,
                                tint = if (state.driverOnline) {
                                    ToiBrand.OnlineBright
                                } else {
                                    Color.White.copy(alpha = 0.8f)
                                }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(Color.White.copy(alpha = 0.14f))
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Tài xế đối tác · TỚI",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.62f)
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = "Hạng Vàng",
                            style = MaterialTheme.typography.labelMedium,
                            color = ToiBrand.Amber,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = { state.switchToRider() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.4f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = ToiBrand.Teal)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(text = "Chuyển sang hành khách", fontWeight = FontWeight.Bold)
            }

            AccountSectionLabel(text = "Hồ sơ & giấy tờ")
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Column {
                    AccountActionRow(
                        icon = Icons.Rounded.Person,
                        title = "Thông tin cá nhân",
                        subtitle = "Họ tên, ảnh đại diện, SĐT",
                        onClick = {
                            state.showNotice("Hồ sơ cá nhân của Nguyễn Minh đã được xác minh (demo).")
                        }
                    )
                    AccountDivider()
                    AccountActionRow(
                        icon = Icons.Rounded.DirectionsCar,
                        title = "Phương tiện",
                        subtitle = "Toyota Vios · 29A-123.45",
                        onClick = {
                            state.showNotice("Xe Toyota Vios · 29A-123.45 đã được xác minh (demo).")
                        }
                    )
                    AccountDivider()
                    AccountActionRow(
                        icon = Icons.Rounded.ReceiptLong,
                        title = "Giấy tờ xe",
                        subtitle = "Đã xác minh · còn hiệu lực",
                        onClick = {
                            state.showNotice("Giấy tờ xe còn hiệu lực đến 12/2027 (demo).")
                        }
                    )
                    AccountDivider()
                    AccountActionRow(
                        icon = Icons.Rounded.AccountBalanceWallet,
                        title = "Tài khoản nhận tiền",
                        subtitle = "Ví TỚI · •••• 1234",
                        onClick = {
                            state.showNotice("Tài khoản nhận tiền đã liên kết với Ví TỚI (demo).")
                        }
                    )
                }
            }

            AccountSectionLabel(text = "Cài đặt")
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Column {
                    AccountSwitchRow(
                        icon = Icons.Rounded.Notifications,
                        title = "Thông báo chuyến đi",
                        subtitle = "Âm thanh và rung khi có chuyến",
                        checked = tripNotifications,
                        onCheckedChange = { checked ->
                            tripNotifications = checked
                            state.showNotice(
                                if (checked) {
                                    "Đã bật thông báo chuyến đi."
                                } else {
                                    "Đã tắt thông báo chuyến đi."
                                }
                            )
                        }
                    )
                    AccountDivider()
                    AccountActionRow(
                        icon = Icons.Rounded.Language,
                        title = "Ngôn ngữ",
                        subtitle = "$language · Ngôn ngữ hiển thị",
                        onClick = { showLanguageDialog = true }
                    )
                }
            }

            AccountSectionLabel(text = "Hỗ trợ & thông tin")
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.dp, ToiBrand.Line)
            ) {
                Column {
                    AccountActionRow(
                        icon = Icons.Rounded.HelpOutline,
                        title = "Trung tâm trợ giúp",
                        subtitle = "Hotline 1900 1234 · Hỗ trợ 24/7",
                        onClick = {
                            state.showNotice("Trung tâm trợ giúp: gọi 1900 1234 (demo).")
                        }
                    )
                    AccountDivider()
                    AccountActionRow(
                        icon = Icons.Rounded.Info,
                        title = "Về TỚI",
                        subtitle = "Phiên bản 1.3.0 · Thông tin demo",
                        onClick = { state.navigate(ToiDemoScreen.About) }
                    )
                }
            }

            AccountSectionLabel(text = "Phiên đăng nhập")
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showLogoutDialog = true },
                shape = RoundedCornerShape(20.dp),
                color = Color.White,
                border = BorderStroke(1.dp, AccountDanger.copy(alpha = 0.22f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .background(AccountDanger.copy(alpha = 0.1f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Logout,
                            contentDescription = null,
                            tint = AccountDanger,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    ) {
                        Text(
                            text = "Đăng xuất",
                            style = MaterialTheme.typography.titleSmall,
                            color = AccountDanger,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Đăng xuất khỏi tài khoản demo",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = ToiBrand.Muted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
        ToiBottomNav(
            selected = 3,
            onCenterAction = { state.driverPrimaryAction() },
            driver = true,
            onSelect = { index ->
                when (index) {
                    1 -> state.navigate(ToiDemoScreen.DriverTrips)
                    2 -> state.navigate(ToiDemoScreen.DriverIncome)
                    3 -> state.navigate(ToiDemoScreen.DriverAccount)
                    else -> state.navigate(ToiDemoScreen.DriverHome)
                }
            }
        )
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            shape = RoundedCornerShape(24.dp),
            containerColor = Color.White,
            title = {
                Text(
                    text = "Chọn ngôn ngữ",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column {
                    AccountLanguages.forEach { option ->
                        AccountLanguageOption(
                            label = option,
                            selected = language == option,
                            onClick = {
                                language = option
                                showLanguageDialog = false
                                state.showNotice("Đã đổi ngôn ngữ sang $option.")
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showLanguageDialog = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
                ) {
                    Text(text = "Đóng", fontWeight = FontWeight.Bold)
                }
            }
        )
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            shape = RoundedCornerShape(24.dp),
            containerColor = Color.White,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.Logout,
                    contentDescription = null,
                    tint = AccountDanger,
                    modifier = Modifier.size(26.dp)
                )
            },
            title = {
                Text(
                    text = "Đăng xuất tài xế?",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Bạn sẽ ngừng nhận chuyến cho đến khi đăng nhập lại. Dữ liệu demo được giữ nguyên.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Muted
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLogoutDialog = false
                        state.showNotice("Đã đăng xuất tài khoản tài xế.")
                        state.switchToDriver()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = AccountDanger)
                ) {
                    Text(text = "Đăng xuất", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showLogoutDialog = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Muted)
                ) {
                    Text(text = "Ở lại")
                }
            }
        )
    }
}

@Composable
private fun AccountHeader(onBack: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        shadowElevation = 2.dp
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
                    .size(42.dp)
                    .clickable(onClick = onBack),
                shape = CircleShape,
                color = ToiBrand.Sand
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.ArrowBack,
                        contentDescription = "Quay lại",
                        tint = ToiBrand.Navy,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = "Tài khoản tài xế",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Hồ sơ, giấy tờ và cài đặt",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }
}

@Composable
private fun AccountSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ToiBrand.Muted,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp)
    )
}

@Composable
private fun AccountActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(ToiBrand.Mint, CircleShape),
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
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = ToiBrand.Muted,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun AccountSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(ToiBrand.Mint, CircleShape),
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
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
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
private fun AccountDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 64.dp)
            .height(1.dp)
            .background(ToiBrand.Line)
    )
}

@Composable
private fun AccountLanguageOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) ToiBrand.Mint else ToiBrand.Sand
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}
