package dev.ridehailing.mobile.presentation.rider.promotions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TwoWheeler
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
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.navigation.production.ProductionGreen
import dev.ridehailing.mobile.presentation.navigation.production.ProductionGreenContainer
import dev.ridehailing.mobile.presentation.navigation.production.ProductionInk
import dev.ridehailing.mobile.presentation.navigation.production.ProductionLine
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme

/**
 * Static TỚI promotions tab. There is no production promotion repository on
 * this backend, so this screen intentionally offers information only: it has
 * no apply/claim action that could pretend a server-side discount exists.
 */
@Composable
fun RiderPromotionsScreen(modifier: Modifier = Modifier) {
    MaterialTheme(colorScheme = ProductionToiColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.screenHorizontal)
                    .padding(top = Spacing.large, bottom = Spacing.extraLarge),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium)
            ) {
                ScreenHeader(
                    eyebrow = "Ưu đãi",
                    title = "Ưu đãi dành cho bạn",
                    subtitle = "Thông tin chương trình TỚI tham khảo trên thiết bị."
                )

                PromoHero()

                PromoOfferCard(
                    icon = Icons.Rounded.TwoWheeler,
                    title = "Giảm 15.000đ cho Xe máy",
                    description = "Chương trình dành cho chuyến Xe máy tiếp theo của bạn.",
                    code = "XEMAY15"
                )

                PromoOfferCard(
                    icon = Icons.Rounded.Schedule,
                    title = "Miễn phí huỷ chuyến",
                    description = "Huỷ trong 5 phút đầu, không mất phí.",
                    code = "FREECANCEL"
                )

                SectionCard(
                    title = "Điều kiện áp dụng",
                    subtitle = "Thông tin tham khảo trên thiết bị."
                ) {
                    Text(
                        text = "Mỗi ưu đãi chỉ dùng một lần cho một chuyến. " +
                            "Ưu đãi không quy đổi thành tiền mặt.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Máy chủ chưa cung cấp dịch vụ áp dụng mã ưu đãi, " +
                            "nên màn hình này chỉ hiển thị thông tin chương trình.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun PromoHero(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(ProductionInk, ProductionGreen)
                )
            )
            .padding(horizontal = 18.dp, vertical = 18.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "ƯU ĐÃI THAM KHẢO",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.75f)
                )
                Text(
                    text = "Giảm 20% chuyến đầu tiên",
                    style = MaterialTheme.typography.titleLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    text = "Mã TỚI20 · Áp dụng cho Xe máy và Ô tô",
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
private fun PromoOfferCard(
    icon: ImageVector,
    title: String,
    description: String,
    code: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        contentColor = ProductionInk,
        border = BorderStroke(1.dp, ProductionLine)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.medium),
            verticalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(ProductionGreenContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = ProductionGreen,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = Spacing.small)
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = ProductionInk,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = ProductionGreenContainer
            ) {
                Text(
                    text = "Mã $code",
                    style = MaterialTheme.typography.labelSmall,
                    color = ProductionGreen,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
    }
}
