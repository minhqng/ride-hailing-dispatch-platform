package dev.ridehailing.mobile.presentation.auth

import android.app.Activity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import dev.ridehailing.mobile.presentation.toi.rememberAppVersion

/**
 * Muted ink for small copy on the white form card. 8.2:1 on white and above
 * 4.5:1 on the sand page background.
 */
internal val AuthInk = Color(0xFF4A4F57)

/**
 * Accessible orange for primary actions. White copy reaches 5.2:1; the vivid
 * brand coral alone would only reach 3.1:1 against white.
 */
internal val AuthOrange = Color(0xFFC63C1B)

/** Dark amber copy for the pending-approval pill on a warm amber tint. */
internal val AuthPendingInk = Color(0xFF6B4400)

private val AuthCardShape = RoundedCornerShape(28.dp)
private val AuthFieldShape = RoundedCornerShape(16.dp)

/**
 * Shared shell for the production Login and Register screens.
 *
 * Sand page background, TỚI wordmark, and a scrollable column that respects the
 * IME and system bars. The status/navigation bar icons switch to dark because
 * the auth surface is light.
 */
@Composable
internal fun AuthPage(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    SetLightSystemBars()

    Box(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        AuthBackdrop()
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp),
            content = content
        )
    }
}

@Composable
private fun AuthBackdrop() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ToiBrand.Sand)
    ) {
        // Warm peach wash at the top, fading into cream. No photo and no
        // decorative text, so the form itself stays the focus.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            ToiBrand.Mint.copy(alpha = 0.72f),
                            ToiBrand.Sand.copy(alpha = 0f),
                        )
                    )
                )
        )
    }
}

@Composable
private fun SetLightSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val activity = view.context as? Activity
        val controller = activity?.window?.let {
            WindowCompat.getInsetsController(it, view)
        }
        val oldStatus = controller?.isAppearanceLightStatusBars
        val oldNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = true
        controller?.isAppearanceLightNavigationBars = true
        onDispose {
            controller?.let { c ->
                if (oldStatus != null) c.isAppearanceLightStatusBars = oldStatus
                if (oldNav != null) c.isAppearanceLightNavigationBars = oldNav
            }
        }
    }
}

/** White rounded badge around the TỚI mark, matching the in-app top bar. */
@Composable
internal fun AuthBrandHeader(modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color.White.copy(alpha = 0.94f),
            border = BorderStroke(1.dp, ToiBrand.Line),
            shadowElevation = 4.dp
        ) {
            Box(modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)) {
                ToiWordmark(markSize = 32.dp)
            }
        }
        Text(
            text = ToiBrand.TAGLINE,
            style = MaterialTheme.typography.bodySmall,
            color = AuthInk,
            modifier = Modifier.padding(top = 8.dp, start = 2.dp)
        )
    }
}

/** Navy page heading plus a supporting line. */
@Composable
internal fun AuthHero(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    topPadding: Dp = 26.dp
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineLarge,
        color = ToiBrand.Navy,
        fontWeight = FontWeight.ExtraBold,
        modifier = modifier
            .padding(top = topPadding)
            .semantics { heading() }
    )
    Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = AuthInk,
        modifier = Modifier.padding(top = 6.dp)
    )
}

/** Rounded white form card used by every auth state. */
@Composable
internal fun AuthCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = AuthCardShape,
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line),
        shadowElevation = 6.dp
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
            content = content
        )
    }
}

/** Accessible orange primary action with a trailing arrow. */
@Composable
internal fun AuthPrimaryButton(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = AuthOrange,
            contentColor = Color.White,
            disabledContainerColor = ToiBrand.Line,
            disabledContentColor = AuthInk
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 2.dp,
            pressedElevation = 0.dp
        )
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Icon(
            imageVector = Icons.Rounded.ArrowForward,
            contentDescription = null,
            modifier = Modifier
                .padding(start = 8.dp)
                .size(18.dp)
        )
    }
}

/**
 * Text link with the action highlighted in orange while the whole sentence
 * remains the accessible label.
 */
@Composable
internal fun AuthLinkButton(
    prefix: String,
    action: String,
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    TextButton(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .semantics { this.contentDescription = contentDescription },
        contentPadding = PaddingValues(vertical = 10.dp)
    ) {
        Text(
            text = buildAnnotatedString {
                append(prefix)
                withStyle(SpanStyle(color = AuthOrange, fontWeight = FontWeight.Bold)) {
                    append(action)
                }
            },
            style = MaterialTheme.typography.labelLarge,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Medium
        )
    }
}

/** Account / password style field with a soft brand badge leading icon. */
@Composable
internal fun AuthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    leadingIcon: ImageVector,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    isPassword: Boolean = false
) {
    var revealed by rememberSaveable { mutableStateOf(false) }
    val masked = isPassword && !revealed

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        shape = AuthFieldShape,
        textStyle = MaterialTheme.typography.bodyLarge.copy(
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Medium
        ),
        visualTransformation = if (masked) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isPassword) KeyboardType.Password else keyboardType,
            imeAction = imeAction
        ),
        leadingIcon = {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = AuthOrange,
                    modifier = Modifier.size(18.dp)
                )
            }
        },
        trailingIcon = if (isPassword) {
            {
                IconButton(
                    onClick = { revealed = !revealed },
                    modifier = Modifier.size(56.dp)
                ) {
                    Icon(
                        imageVector = if (revealed) {
                            Icons.Rounded.VisibilityOff
                        } else {
                            Icons.Rounded.Visibility
                        },
                        contentDescription = if (revealed) {
                            "Ẩn mật khẩu"
                        } else {
                            "Hiện mật khẩu"
                        },
                        tint = AuthInk,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        } else {
            null
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AuthOrange,
            unfocusedBorderColor = ToiBrand.Line,
            focusedLabelColor = AuthOrange,
            unfocusedLabelColor = AuthInk,
            cursorColor = AuthOrange,
            focusedTextColor = ToiBrand.Navy,
            unfocusedTextColor = ToiBrand.Navy,
            focusedPlaceholderColor = AuthInk,
            unfocusedPlaceholderColor = AuthInk
        ),
        modifier = modifier.fillMaxWidth()
    )
}

/** Quiet inline note used for the security hint and pending-approval copy. */
@Composable
internal fun AuthInlineNote(
    icon: ImageVector,
    text: String,
    modifier: Modifier = Modifier,
    containerColor: Color = ToiBrand.Mint,
    iconTint: Color = AuthOrange,
    textColor: Color = AuthInk
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(17.dp)
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = textColor,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

/** Terms and build version shown beneath the form card. */
@Composable
internal fun AuthLegalFooter(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Bằng việc tiếp tục, bạn đồng ý với Điều khoản dịch vụ và " +
                "Chính sách bảo mật của TỚI.",
            style = MaterialTheme.typography.labelSmall,
            color = AuthInk,
            textAlign = TextAlign.Center
        )
        Text(
            text = "TỚI · Phiên bản ${rememberAppVersion()}",
            style = MaterialTheme.typography.labelSmall,
            color = ToiBrand.Muted,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}
