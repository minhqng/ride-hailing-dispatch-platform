package dev.ridehailing.mobile.presentation.toi

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Static "About TỚI" page shared by the Rider and Driver accounts. The version
 * is a literal because the presentation module has no BuildConfig.
 */
@Composable
fun ToiAboutScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToiTripBackButton(onClick = onBack)
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "Về TỚI",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = ToiBrand.Navy,
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text(
                        text = "TỚI",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 1.sp,
                    )
                    Text(
                        text = "Đặt xe demo cho môn Mobile",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Text(
                        text = "Phiên bản 1.3.5 (demo môn Mobile)",
                        style = MaterialTheme.typography.labelMedium,
                        color = ToiBrand.Mint,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }

            AboutCard(title = "Kiến trúc") {
                AboutBullet("Giao diện Jetpack Compose, luồng dữ liệu một chiều theo MVVM.")
                AboutBullet("Backend .NET cung cấp chuyến đi, báo giá và xác thực.")
                AboutBullet("Bản đồ OpenStreetMap, chỉ đường bằng Valhalla.")
                AboutBullet("Một APK cho cả vai trò hành khách và tài xế.")
            }

            AboutCard(title = "Mã nguồn") {
                Text(
                    text = "Repo demo: github.com/minhqng/ride-hailing-dispatch-platform",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Navy,
                )
                Text(
                    text = "Liên kết chỉ để tham khảo; bản demo không kèm khoá bí mật.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                shape = RoundedCornerShape(18.dp),
                color = ToiBrand.Mint.copy(alpha = 0.55f),
                border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.25f)),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Dữ liệu demo, không phải sản phẩm thương mại.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }
    }
}

/**
 * Shared account entry row used by the production Rider and Driver account
 * tabs. The caller owns navigation; this row only exposes the affordance.
 */
@Composable
fun ToiAboutEntryRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(ToiBrand.Mint, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = "Về TỚI",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Phiên bản 1.3.5 · Thông tin demo",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                )
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = ToiBrand.Muted,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun AboutCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
            )
            Spacer(modifier = Modifier.size(8.dp))
            content()
        }
    }
}

@Composable
private fun AboutBullet(text: String) {
    Row(modifier = Modifier.padding(top = 6.dp)) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .size(4.dp)
                .background(ToiBrand.Teal, RoundedCornerShape(50)),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(start = 9.dp),
        )
    }
}
