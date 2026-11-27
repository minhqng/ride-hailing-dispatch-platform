package dev.ridehailing.mobile.presentation.rider.promotions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiWordmark

/**
 * Truthful promotions tab in the original TỚI gradient/card language.
 *
 * The production backend exposes no promotion list on this screen, so there is
 * no apply/claim action and no fake code, percentage or expiry. The only real
 * promotion path is entering and validating a code on the Booking screen; this
 * screen explains that path and where the resulting discount is visible.
 *
 * Because no server feed or loader exists, this tab intentionally has no
 * auto-refresh loop: polling here would only spend battery without new data.
 */
@Composable
fun RiderPromotionsScreen(modifier: Modifier = Modifier) {
    MaterialTheme(colorScheme = ToiPromotionsColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(top = 14.dp, bottom = 26.dp)
            ) {
                PromotionsHeader()

                Spacer(modifier = Modifier.height(12.dp))
                PromoHero()

                Spacer(modifier = Modifier.height(18.dp))
                PromotionsSectionLabel(text = "Cách nhận ưu đãi")

                PromoTruthCard()

                Spacer(modifier = Modifier.height(10.dp))
                PromoStepCard(
                    step = "Bước 1",
                    icon = Icons.Rounded.LocalOffer,
                    title = "Nhập mã ở bước đặt xe",
                    description = "Mở màn hình Đặt xe, nhập điểm đón, điểm đến rồi nhập mã ưu đãi."
                )

                Spacer(modifier = Modifier.height(10.dp))
                PromoStepCard(
                    step = "Bước 2",
                    icon = Icons.Rounded.Schedule,
                    title = "Kiểm tra giá trước khi xác nhận",
                    description = "Giá chuyến và mức giảm, nếu có, hiển thị trước khi bạn đặt."
                )

                Spacer(modifier = Modifier.height(10.dp))
                PromoStepCard(
                    step = "Sau chuyến",
                    icon = Icons.Rounded.ReceiptLong,
                    title = "Đối chiếu trong hoá đơn",
                    description = "Hoá đơn trong Lịch sử chuyến đi ghi rõ ưu đãi và số tiền đã thu."
                )

                Spacer(modifier = Modifier.height(16.dp))
                PromoConditionsCard()

                Text(
                    text = "TỚI · Ưu đãi chỉ áp dụng sau khi máy chủ xác nhận mã.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(start = 4.dp, top = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun PromotionsHeader() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "ƯU ĐÃI",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Teal,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Mã ưu đãi",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Mã được nhập và xác nhận ở bước đặt xe.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        ToiWordmark(markSize = 26.dp)
    }
}

@Composable
private fun PromoHero() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(ToiBrand.Navy, ToiBrand.Teal)
                )
            )
            .padding(horizontal = 18.dp, vertical = 18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "TỚI · ƯU ĐÃI",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.72f),
                    letterSpacing = 1.2.sp
                )
                Text(
                    text = "Mã ưu đãi nhập khi đặt xe",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    text = "Không có mã mặc định. Mức giảm, nếu có, được hiển thị " +
                        "trước khi bạn xác nhận chuyến.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .background(Color.White.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocalOffer,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(23.dp)
                )
            }
        }
    }
}

@Composable
private fun PromoTruthCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalOffer,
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
                        text = "Ưu đãi được xác nhận khi đặt xe",
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Màn hình này không hiển thị mã hay mức giảm mặc định.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                shape = RoundedCornerShape(14.dp),
                color = ToiBrand.Sand
            ) {
                Text(
                    text = "Không có nút áp dụng tại đây. Bạn nhập mã ở bước đặt xe " +
                        "để hệ thống kiểm tra.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Navy,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp)
                )
            }
        }
    }
}

@Composable
private fun PromoStepCard(
    step: String,
    icon: ImageVector,
    title: String,
    description: String
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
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
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Surface(
                    modifier = Modifier.padding(top = 6.dp),
                    shape = CircleShape,
                    color = ToiBrand.Sand
                ) {
                    Text(
                        text = step,
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Teal,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PromoConditionsCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = "Lưu ý",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            Text(
                text = "Ưu đãi chỉ được áp dụng khi hệ thống xác nhận mã bạn nhập " +
                    "ở bước đặt xe.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                textAlign = TextAlign.Start,
                modifier = Modifier.padding(top = 6.dp)
            )
            Text(
                text = "Mức giảm, nếu có, hiển thị trước khi bạn xác nhận chuyến và " +
                    "được ghi lại trong hoá đơn.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
private fun PromotionsSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ToiBrand.Muted,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)
    )
}

/**
 * Scoped light TỚI scheme for the promotions tab. Theme ownership stays in the
 * design system; this only remaps the Material roles used by the cards.
 */
private val ToiPromotionsColorScheme = LightColorScheme.copy(
    primary = ToiBrand.Teal,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Teal,
    secondary = ToiBrand.Navy,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Navy,
    surface = Color.White,
    onSurface = ToiBrand.Navy,
    surfaceVariant = ToiBrand.Sand,
    onSurfaceVariant = ToiBrand.Muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = ToiBrand.Sand,
    surfaceContainerHigh = Color(0xFFF1ECE4),
    surfaceContainerHighest = Color(0xFFEAE3D9),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line
)
