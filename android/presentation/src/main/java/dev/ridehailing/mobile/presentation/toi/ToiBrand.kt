package dev.ridehailing.mobile.presentation.toi

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** TỚI brand tokens. The wordmark keeps the Vietnamese diacritic. */
object ToiBrand {
    const val NAME = "TỚI"
    const val WORDMARK = "tới"
    const val TAGLINE = "Tới nơi, đúng hẹn."

    /** Deep ink; used for dark surfaces and primary text. */
    val Navy = Color(0xFF0E1220)
    val NavySoft = Color(0xFF1B2136)

    /**
     * Vivid coral, **decorative only**: map markers, pulse dots, focus/selection
     * borders and the raised shell action. Measured 3.10:1 against white, which
     * clears the 3:1 non-text bar but not the 4.5:1 text bar — never place label
     * text or a small icon on it, and never use it as a text colour on a light
     * surface. Use [Teal] for anything readable on light and [TealBright] on dark.
     */
    val Coral = Color(0xFFFF5A36)

    /**
     * Deep coral: the accent for **text, icons and filled buttons**.
     *
     * Historically an alias of [Coral] (`Teal = #FF5A36`), which made ~200 call
     * sites render small labels at 3.10:1. Retargeting the token — not the call
     * sites — fixes them all at once, measured against the real surfaces:
     * 5.54:1 on white, 5.05:1 on sand, 4.75:1 on the peach/mint tint, and
     * 5.54:1 for white content on a filled `Teal` surface. The name is kept so
     * no screen needs a second palette.
     */
    val Teal = Color(0xFFBC3C0A)

    /** On-dark accent: 8.32:1 on `Navy`, for text/icons over dark surfaces. */
    val TealBright = Color(0xFFFF8E72)

    /** Warm peach tint and cream background. */
    val Mint = Color(0xFFFFE9E2)
    val Sand = Color(0xFFF7F4EF)

    // Small status text sits on white/cream: #FFC24B is 1.61:1, so the text
    // token is a deep amber (5.2:1) and the vivid one stays for decorative fills.
    val Amber = Color(0xFF8A5A00)
    val AmberBright = Color(0xFFFFC24B)
    // Status text and dots read on white/sand: #12B76A is only 2.62:1, so the
    // text token takes a deeper green (5.2:1) and the vivid one stays decorative.
    val Online = Color(0xFF067647)
    val OnlineBright = Color(0xFF4ADE80)
    val Ink = Color(0xFF0E1220)
    // 4.08:1 on surfaceContainerHigh (#EDE6DD) was below AA; this is 5.0:1 there
    // and 6.4:1 on white.
    val Muted = Color(0xFF5B6068)
    val Line = Color(0xFFE9E2DA)
}

/**
 * Compact squircle mark: a lowercase "t" with a mint accent dot. It is
 * intentionally smaller and rounder than the original pin so it reads as a
 * friendly app badge at 24–32 dp.
 */
@Composable
fun ToiLogoMark(
    size: Dp = 30.dp,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.34f))
            .background(
                Brush.linearGradient(
                    colors = listOf(ToiBrand.Teal, ToiBrand.Navy)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = "t",
            color = Color.White,
            fontSize = (size.value * 0.62f).sp,
            fontWeight = FontWeight.Black,
            modifier = Modifier.offset(y = (-size.value * 0.03f).dp)
        )
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = size * 0.16f, end = size * 0.16f)
                .size(size * 0.15f)
                .background(ToiBrand.AmberBright, CircleShape)
        )
    }
}

/** Compact lowercase wordmark: mark + "tới" with tight tracking. */
@Composable
fun ToiWordmark(
    light: Boolean = false,
    modifier: Modifier = Modifier,
    markSize: Dp = 30.dp
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        ToiLogoMark(size = markSize)
        Text(
            text = ToiBrand.WORDMARK,
            style = MaterialTheme.typography.headlineSmall,
            fontSize = (markSize.value * 0.78f).sp,
            fontWeight = FontWeight.Black,
            letterSpacing = (-0.8).sp,
            color = if (light) Color.White else ToiBrand.Navy,
            modifier = Modifier.padding(start = markSize * 0.1f)
        )
    }
}
