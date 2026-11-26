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
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.LocalOffer
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.presentation.toi.ToiBottomNav
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiPromoCard

@Composable
fun ToiPromotionsScreen(
    state: ToiDemoState,
    modifier: Modifier = Modifier
) {
    val useNow: () -> Unit = {
        state.applyPromo()
        state.back()
    }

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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Ưu đãi dành cho bạn",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Chọn ưu đãi cho chuyến đi tiếp theo",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(4.dp))
            ToiPromoCard()
            Spacer(modifier = Modifier.height(10.dp))
            Button(
                onClick = useNow,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ToiBrand.Teal,
                    contentColor = Color.White
                )
            ) {
                Text(
                    text = "Dùng ngay · Mã TỚI20",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = if (state.promoApplied) {
                    "Ưu đãi 20% đang áp dụng cho chuyến tiếp theo."
                } else {
                    "Áp dụng cho chuyến Xe máy hoặc Ô tô kế tiếp."
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (state.promoApplied) ToiBrand.Teal else ToiBrand.Muted,
                modifier = Modifier.padding(top = 6.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            PromotionOfferCard(
                icon = Icons.Rounded.TwoWheeler,
                title = "Giảm 15.000đ cho Xe máy",
                description = "Áp dụng cho chuyến Xe máy tiếp theo của bạn.",
                code = "XEMAY15",
                onUse = useNow
            )

            Spacer(modifier = Modifier.height(10.dp))

            PromotionOfferCard(
                icon = Icons.Rounded.Schedule,
                title = "Miễn phí huỷ chuyến",
                description = "Huỷ trong 5 phút đầu, không mất phí.",
                code = "FREECANCEL",
                onUse = useNow
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.LocalOffer,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Điều kiện áp dụng",
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
            Text(
                text = "Mỗi ưu đãi chỉ dùng một lần cho một chuyến. Ưu đãi không quy đổi thành tiền mặt.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 4.dp)
            )
            Text(
                text = "",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 10.dp, bottom = 20.dp)
            )
        }

        ToiBottomNav(
            selected = 2,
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
}

@Composable
private fun PromotionOfferCard(
    icon: ImageVector,
    title: String,
    description: String,
    code: String,
    onUse: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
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
                }
            }

            Row(
                modifier = Modifier.padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = ToiBrand.Sand
                ) {
                    Text(
                        text = code,
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Teal,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = onUse) {
                    Text(
                        text = "Dùng ngay",
                        color = ToiBrand.Teal,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
