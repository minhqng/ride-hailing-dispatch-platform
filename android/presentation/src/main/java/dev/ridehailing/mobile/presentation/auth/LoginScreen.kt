package dev.ridehailing.mobile.presentation.auth

import android.app.Activity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.R
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiWordmark

/**
 * Auth screen shell for Member D mobile platform (D-W02-07).
 *
 * Rules:
 * - Collects [AuthUiState] using lifecycle-aware [collectAsStateWithLifecycle] (D-W02-05).
 * - Emits [AuthUiAction] on user interactions (D-W02-04).
 * - Structurally neutral account input field; zero invented credential wire schemas.
 * - Respects the IME (D-W02-10): the form scrolls and the CTA stays with it.
 * - Keeps text semantics for tests/accessibility; no testTag-only selectors.
 */
@Composable
fun LoginScreen(
    modifier: Modifier = Modifier,
    viewModel: AuthViewModel = viewModel(),
    onLoginSuccess: (UserRole) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val authenticatedRole by viewModel.authenticatedRole.collectAsStateWithLifecycle()

    LaunchedEffect(authenticatedRole) {
        authenticatedRole?.let(onLoginSuccess)
    }

    LoginScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun LoginScreenContent(
    uiState: AuthUiState,
    onAction: (AuthUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val contentState = uiState as? AuthUiState.Content
    val accountId = contentState?.accountIdentifier ?: ""
    val isSubmitEnabled = contentState?.isSubmitEnabled ?: false

    val view = LocalView.current
    DisposableEffect(view) {
        val activity = view.context as? Activity
        val controller = activity?.window?.let {
            WindowCompat.getInsetsController(it, view)
        }
        val oldStatus = controller?.isAppearanceLightStatusBars
        val oldNav = controller?.isAppearanceLightNavigationBars
        controller?.isAppearanceLightStatusBars = false
        controller?.isAppearanceLightNavigationBars = false
        onDispose {
            controller?.let { c ->
                if (oldStatus != null) c.isAppearanceLightStatusBars = oldStatus
                if (oldNav != null) c.isAppearanceLightNavigationBars = oldNav
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        LoginBackdrop()
        Column(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            LoginTopBar()

            when (uiState) {
                is AuthUiState.Loading -> Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 28.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = Color.White,
                ) {
                    LoadingState(
                        message = "Đang xác thực phiên.",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                    )
                }
                is AuthUiState.Error -> Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 28.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = Color.White,
                ) {
                    ErrorState(
                        title = "Không thể đăng nhập",
                        message = uiState.message,
                        retryText = if (uiState.canRetry) "Thử lại" else null,
                        onRetryClick = { onAction(AuthUiAction.Retry) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                    )
                }
                is AuthUiState.Initial,
                is AuthUiState.Recovering,
                is AuthUiState.Content -> {
                    Text(
                        text = "Đăng nhập",
                        style = MaterialTheme.typography.headlineLarge,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .padding(top = 26.dp)
                            .semantics { heading() },
                    )
                    Text(
                        text = "Chào mừng bạn quay lại TỚI.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.padding(top = 4.dp),
                    )

                    LoginFormCard(
                        accountId = accountId,
                        isSubmitEnabled = isSubmitEnabled,
                        onIdentifierChange = {
                            onAction(AuthUiAction.IdentifierChanged(it))
                        },
                        onSubmit = { onAction(AuthUiAction.SubmitLogin) },
                    )

                    LegalFooter()
                }
            }
        }
    }
}

@Composable
private fun LoginBackdrop() {
    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(R.drawable.toi_login_bg),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .blur(3.dp),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            ToiBrand.Navy.copy(alpha = 0.84f),
                            ToiBrand.Navy.copy(alpha = 0.52f),
                            ToiBrand.Navy.copy(alpha = 0.92f),
                        ),
                    ),
                ),
        )
    }
}

@Composable
private fun LoginTopBar() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            ToiWordmark(
                light = true,
                markSize = 54.dp,
            )
            Text(
                text = "Tới nơi, đúng hẹn.",
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.68f),
                modifier = Modifier.padding(top = 2.dp, start = 2.dp),
            )
        }
        Surface(
            shape = CircleShape,
            color = Color.White.copy(alpha = 0.10f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
        ) {
            Text(
                text = "Hỗ trợ",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 13.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun BrandRouteCard() {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp),
        shape = RoundedCornerShape(26.dp),
        color = ToiBrand.Navy,
    ) {
        Box(modifier = Modifier.height(154.dp)) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val route = Path().apply {
                    moveTo(size.width * 0.62f, size.height * 0.24f)
                    cubicTo(
                        size.width * 0.74f,
                        size.height * 0.40f,
                        size.width * 0.84f,
                        size.height * 0.58f,
                        size.width * 0.90f,
                        size.height * 0.82f,
                    )
                }
                drawPath(
                    path = route,
                    color = ToiBrand.Coral.copy(alpha = 0.55f),
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
                drawCircle(
                    color = ToiBrand.Coral,
                    radius = 6.dp.toPx(),
                    center = androidx.compose.ui.geometry.Offset(
                        size.width * 0.62f,
                        size.height * 0.24f,
                    ),
                )
                drawCircle(
                    color = Color.White,
                    radius = 4.dp.toPx(),
                    center = androidx.compose.ui.geometry.Offset(
                        size.width * 0.90f,
                        size.height * 0.82f,
                    ),
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = "TỚI đồng hành",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.62f),
                        letterSpacing = androidx.compose.ui.unit.TextUnit.Unspecified,
                    )
                    Text(
                        text = "Tới nơi, đúng hẹn.",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                    Text(
                        text = "Đặt xe nhanh · Tài xế xác thực · Giá rõ ràng",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f),
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Place,
                        contentDescription = null,
                        tint = ToiBrand.Coral,
                        modifier = Modifier.size(15.dp),
                    )
                    Text(
                        text = "Hà Nội và các tỉnh thành",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.padding(start = 5.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun LoginFormCard(
    accountId: String,
    isSubmitEnabled: Boolean,
    onIdentifierChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp),
        shape = RoundedCornerShape(26.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line),
        shadowElevation = 4.dp,
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "Tài khoản",
                style = MaterialTheme.typography.labelMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
            )
            OutlinedTextField(
                value = accountId,
                onValueChange = onIdentifierChange,
                placeholder = { Text("Nhập mã tài khoản") },
                singleLine = true,
                shape = RoundedCornerShape(15.dp),
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = ToiBrand.Teal,
                    unfocusedBorderColor = ToiBrand.Line,
                    cursorColor = ToiBrand.Teal,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
            )
            Text(
                text = "Dùng cùng một ứng dụng cho hành khách và tài xế.",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 8.dp),
            )

            Button(
                onClick = onSubmit,
                enabled = isSubmitEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
                    .height(54.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ToiBrand.Teal,
                    contentColor = Color.White,
                    disabledContainerColor = ToiBrand.Teal.copy(alpha = 0.28f),
                    disabledContentColor = Color.White.copy(alpha = 0.82f),
                ),
            ) {
                Text(
                    text = "Đăng nhập",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Icon(
                    imageVector = Icons.Rounded.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(start = 7.dp)
                        .size(18.dp),
                )
            }

            Row(
                modifier = Modifier.padding(top = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = "Thông tin chỉ dùng để xác thực phiên trên thiết bị này.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun LegalFooter() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 18.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "Bằng việc tiếp tục, bạn đồng ý với Điều khoản dịch vụ và Chính sách bảo mật của TỚI.",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.62f),
            textAlign = TextAlign.Center,
        )
        Text(
            text = "TỚI · Phiên bản 1.1.0",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.52f),
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}
