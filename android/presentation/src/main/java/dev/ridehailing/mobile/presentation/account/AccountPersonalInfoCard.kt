package dev.ridehailing.mobile.presentation.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.auth.AccountProfile
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/** Shown for a profile value the server genuinely returned as empty. */
internal const val ProfileValueMissing: String = "Chưa cập nhật"

/**
 * Personal-information card shared by the Rider and Driver account tabs.
 *
 * Every value is a real Identity field. The single interactive control is the
 * edit action, and it is rendered only when the caller supplies one, so a build
 * without the profile contract cannot show a dead "Sửa" affordance.
 */
@Composable
fun AccountPersonalInfoCard(
    profile: AccountProfile,
    onEdit: (() -> Unit)?,
    modifier: Modifier = Modifier,
    extraRows: @Composable (() -> Unit)? = null
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        // The card surface is always white; theme-driven row colors must resolve
        // against the light scheme or they vanish on white in dark theme.
        MaterialTheme(colorScheme = LightColorScheme) {
        Column {
            Row(
                modifier = Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "THÔNG TIN CÁ NHÂN",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Dùng khi tài xế liên hệ bạn",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
                if (onEdit != null) {
                    TextButton(
                        onClick = onEdit,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("account-edit-profile")
                            .semantics { contentDescription = "Sửa thông tin cá nhân" }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(text = "Sửa")
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = ToiBrand.Line
            )

            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InfoRow(
                    label = "Họ và tên",
                    value = profile.displayName?.takeIf { it.isNotBlank() } ?: ProfileValueMissing
                )
                InfoRow(
                    label = "Số điện thoại",
                    value = profile.phone?.takeIf { it.isNotBlank() } ?: ProfileValueMissing
                )
                InfoRow(label = "Vai trò", value = profile.role.displayLabel())
                InfoRow(label = "Tài khoản đăng nhập", value = profile.accountId)
                InfoRow(
                    label = "Trạng thái tài khoản",
                    value = if (profile.disabled) "Đã khoá" else "Đang hoạt động",
                    valueColor = if (profile.disabled) {
                        MaterialTheme.colorScheme.error
                    } else {
                        ToiBrand.Online
                    }
                )
                extraRows?.invoke()
            }
        }
        }
    }
}

internal fun UserRole.displayLabel(): String = when (this) {
    UserRole.RIDER -> "Hành khách"
    UserRole.DRIVER -> "Tài xế"
}

/** Compact skeleton so a pending read never shows a fabricated value. */
@Composable
fun AccountPersonalInfoPlaceholder(
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)?
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        MaterialTheme(colorScheme = LightColorScheme) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "THÔNG TIN CÁ NHÂN",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Đang tải thông tin cá nhân…",
                style = MaterialTheme.typography.bodyMedium,
                color = ToiBrand.Navy,
                modifier = Modifier.padding(top = 6.dp)
            )
            if (onRetry != null) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(
                    onClick = onRetry,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(text = "Thử lại")
                }
            }
        }
        }
    }
}
