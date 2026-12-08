package dev.ridehailing.mobile.presentation.rider.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.account.AccountPersonalInfoCard
import dev.ridehailing.mobile.presentation.account.AccountPersonalInfoPlaceholder
import dev.ridehailing.mobile.presentation.account.AccountProfileEditSheet
import dev.ridehailing.mobile.presentation.account.AccountProfileUiAction
import dev.ridehailing.mobile.presentation.account.AccountProfileUiState
import dev.ridehailing.mobile.presentation.account.AccountProfileViewModel
import dev.ridehailing.mobile.presentation.account.AccountEditorState
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralAction
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralInk
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiAction
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiState
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipUiState
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipViewModel
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiAboutEntryRow
import dev.ridehailing.mobile.presentation.toi.ToiInitialsAvatar
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first

/** Membership is the only server feed on this tab; 30s keeps it current. */
internal val RiderAccountRefreshInterval: Duration = 30.seconds

/**
 * Rider account tab with the original TỚI sand/navy/coral language.
 *
 * It reuses the established RiderHomeViewModel auth-owner seam for sign-out;
 * the screen never clears credentials itself. Profile text comes only from a
 * real session display name supplied by composition or the honest "Tài khoản
 * TỚI" fallback — no name, avatar, location, email or membership value is
 * fabricated. Membership tier, discount, stats and progress come from
 * [RiderMembershipUiState.Content].
 */
@Composable
fun RiderAccountScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderHomeViewModel.Factory? = null,
    membershipViewModelFactory: RiderMembershipViewModel.Factory? = null,
    profileViewModelFactory: AccountProfileViewModel.Factory? = null,
    displayName: String? = null,
    viewModel: RiderHomeViewModel = if (viewModelFactory != null) {
        viewModel(factory = viewModelFactory)
    } else {
        viewModel()
    },
    onSessionEnded: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    val membershipViewModel: RiderMembershipViewModel? = if (membershipViewModelFactory != null) {
        viewModel(factory = membershipViewModelFactory)
    } else {
        null
    }
    val profileViewModel: AccountProfileViewModel? = if (profileViewModelFactory != null) {
        viewModel(factory = profileViewModelFactory)
    } else {
        null
    }
    val profileUiState: AccountProfileUiState? = if (profileViewModel != null) {
        val state by profileViewModel.uiState.collectAsStateWithLifecycle()
        state
    } else {
        null
    }
    val membershipUiState: RiderMembershipUiState? = if (membershipViewModel != null) {
        val state by membershipViewModel.uiState.collectAsStateWithLifecycle()
        state
    } else {
        null
    }
    var logoutAttempted by rememberSaveable { mutableStateOf(false) }

    // Membership is server-owned and has no push channel. Poll it while the
    // tab is STARTED; the loop pauses in the background and stops after a
    // terminal unauthenticated response. retry() publishes Loading
    // synchronously, so awaiting the settled state prevents overlap.
    AutoRefreshEffect(
        interval = RiderAccountRefreshInterval,
        enabled = membershipViewModel != null &&
            membershipUiState !is RiderMembershipUiState.Unauthenticated,
        key = membershipViewModel
    ) {
        val membership = membershipViewModel ?: return@AutoRefreshEffect
        // The ViewModel already starts a read on construction; join that one
        // instead of issuing a duplicate on first entry.
        if (membership.uiState.value !is RiderMembershipUiState.Loading) {
            membership.retry()
        }
        val settled = membership.uiState.first { it !is RiderMembershipUiState.Loading }
        if (settled is RiderMembershipUiState.Error) {
            // Space out automatic retries; the visible card keeps its own
            // "Thử lại" action for immediate recovery.
            error("Membership refresh failed")
        }
    }

    LaunchedEffect(sessionEnded) {
        if (sessionEnded) onSessionEnded()
    }

    RiderAccountScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        membershipUiState = rememberRetainedMembership(membershipUiState),
        onMembershipRetry = membershipViewModel?.let { it::retry } ?: {},
        profileUiState = profileUiState,
        onProfileAction = profileViewModel?.let { it::onAction } ?: {},
        logoutAttempted = logoutAttempted,
        onLogoutAttempted = { logoutAttempted = true },
        displayName = displayName,
        onNavigateToAbout = onNavigateToAbout,
        modifier = modifier
    )
}

@Composable
fun RiderAccountScreenContent(
    uiState: RiderHomeUiState,
    onAction: (RiderHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    membershipUiState: RiderMembershipUiState? = null,
    onMembershipRetry: () -> Unit = {},
    profileUiState: AccountProfileUiState? = null,
    onProfileAction: (AccountProfileUiAction) -> Unit = {},
    logoutAttempted: Boolean = false,
    onLogoutAttempted: () -> Unit = {},
    displayName: String? = null,
    onNavigateToAbout: () -> Unit = {}
) {
    val content = uiState as? RiderHomeUiState.Content
    val signingOut = content?.isSigningOut == true
    val profileContent = profileUiState as? AccountProfileUiState.Content
    // The server-issued display name wins, but a profile payload that omitted
    // the name must not contradict the hero; fill it from the same session
    // display name the rest of the app uses.
    val profile = profileContent?.profile?.let { accountProfileWithFallbackName(it, displayName) }
    // The server-issued display name wins; the composition-supplied name stays
    // as the fallback for a build whose profile read has not settled yet.
    val resolvedName = accountDisplayName(profile?.displayName ?: displayName)
    val initials = accountInitials(profile?.displayName ?: displayName)
    val editor = profileContent?.editor as? AccountEditorState.Open

    MaterialTheme(colorScheme = ToiAccountColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(top = 14.dp, bottom = 26.dp)
            ) {
                AccountHeader()

                Spacer(modifier = Modifier.height(12.dp))

                ProfileHero(
                    displayName = resolvedName,
                    initials = initials,
                    signingOut = signingOut
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Owner priority order: genuine identity and its edit action come
                // before membership, which must not push the person off screen.
                when (profileUiState) {
                    is AccountProfileUiState.Content -> AccountPersonalInfoCard(
                        profile = profile ?: profileUiState.profile,
                        onEdit = { onProfileAction(AccountProfileUiAction.BeginEdit) },
                        extraRows = {
                            // An email/UUID is not a membership code. The row is
                            // omitted rather than relabelled with invented copy.
                            riderAccountIdentifierOrNull(membershipUiState)?.let { memberCode ->
                                InfoRow(label = "Mã thành viên", value = memberCode)
                            }
                            InfoRow(label = "Duyệt tài khoản", value = "Không yêu cầu")
                        }
                    )
                    is AccountProfileUiState.Error -> ProfileUnavailableCard(
                        message = profileUiState.message,
                        onRetry = if (profileUiState.retryable) {
                            { onProfileAction(AccountProfileUiAction.Retry) }
                        } else {
                            null
                        }
                    )
                    else -> if (profileUiState != null) {
                        AccountPersonalInfoPlaceholder(onRetry = null)
                    }
                }

                if (membershipUiState != null) {
                    AccountSectionLabel(text = "Hạng thành viên")
                    AccountMembershipCard(
                        uiState = membershipUiState,
                        onRetry = onMembershipRetry
                    )
                }

                AccountSectionLabel(text = "Thông tin")
                ToiAboutEntryRow(onClick = onNavigateToAbout)

                AccountSectionLabel(text = "Phiên đăng nhập")

                AccountSessionCard(signingOut = signingOut)

                if (signingOut) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = ToiBrand.Sand
                    ) {
                        CheckingStatusIndicator(
                            statusText = "Đang đăng xuất.",
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                content?.statusMessage?.takeIf { logoutAttempted }?.let { message ->
                    Spacer(modifier = Modifier.height(8.dp))
                    LogoutErrorCard(message = message)
                }

                Spacer(modifier = Modifier.height(12.dp))

                AccountLogoutCard(
                    signingOut = signingOut,
                    onLogout = {
                        onLogoutAttempted()
                        onAction(RiderHomeUiAction.EndSession)
                    }
                )

                Text(
                    text = "TỚI · Phiên đăng nhập được quản lý trên thiết bị này.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(start = 4.dp, top = 12.dp)
                )
            }
        }

        if (profile != null && editor != null) {
            AccountProfileEditSheet(
                profile = profile,
                editor = editor,
                onAction = onProfileAction,
                onDismiss = { onProfileAction(AccountProfileUiAction.CancelEdit) }
            )
        }
    }
}

/**
 * Keeps the settled membership card (or its error) visible while the 30s poll
 * runs, so the skeleton only appears for the first read.
 */
@Composable
private fun rememberRetainedMembership(
    state: RiderMembershipUiState?
): RiderMembershipUiState? {
    var lastSettled by remember { mutableStateOf<RiderMembershipUiState?>(null) }
    LaunchedEffect(state) {
        if (state != null && state !is RiderMembershipUiState.Loading) {
            lastSettled = state
        }
    }
    return retainedMembershipState(state, lastSettled)
}

/**
 * Pure retention rule: a Loading refresh reuses the last settled content or
 * error; the first load and a terminal unauthenticated state keep Loading.
 */
internal fun retainedMembershipState(
    current: RiderMembershipUiState?,
    lastSettled: RiderMembershipUiState?
): RiderMembershipUiState? {
    if (current !is RiderMembershipUiState.Loading) return current
    return if (lastSettled is RiderMembershipUiState.Content ||
        lastSettled is RiderMembershipUiState.Error
    ) {
        lastSettled
    } else {
        current
    }
}

@Composable
private fun AccountHeader() {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "TÀI KHOẢN",
                style = MaterialTheme.typography.labelSmall,
                color = BrandCoralInk,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Tài khoản của bạn",
                style = MaterialTheme.typography.titleLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Quản lý phiên đăng nhập TỚI trên thiết bị này.",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        ToiWordmark(markSize = 26.dp)
    }
}

@Composable
private fun ProfileHero(
    displayName: String,
    initials: String,
    signingOut: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = ToiBrand.Navy
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiInitialsAvatar(
                    initials = initials,
                    size = 64.dp
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 14.dp)
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Hành khách · Thiết bị này",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiStatusPill(
                    text = "Hành khách",
                    icon = Icons.Rounded.Person,
                    tint = ToiBrand.TealBright
                )
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .background(
                            if (signingOut) ToiBrand.Amber else ToiBrand.Online,
                            CircleShape
                        )
                )
                Text(
                    text = if (signingOut) "Đang đăng xuất" else "Phiên đang mở",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.82f),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 6.dp)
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
        modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 6.dp)
    )
}

@Composable
private fun AccountSessionCard(
    signingOut: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(
                            if (signingOut) ToiBrand.Amber else ToiBrand.Online,
                            CircleShape
                        )
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp)
                ) {
                    Text(
                        text = if (signingOut) "Đang đăng xuất" else "Phiên đang mở",
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Đăng xuất kết thúc phiên trên thiết bị này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }
        }
    }
}

/**
 * Profile read failure. It keeps the account tab usable (membership and
 * sign-out still work) while stating that personal information is unavailable,
 * instead of showing an empty or invented name.
 */
@Composable
private fun ProfileUnavailableCard(
    message: String,
    onRetry: (() -> Unit)?
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "THÔNG TIN CÁ NHÂN",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = ToiBrand.Navy,
                modifier = Modifier.padding(top = 6.dp)
            )
            if (onRetry != null) {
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

@Composable
private fun LogoutErrorCard(message: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.08f)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
    }
}

@Composable
private fun AccountLogoutCard(
    signingOut: Boolean,
    onLogout: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(enabled = !signingOut, onClick = onLogout)
            .semantics {
                contentDescription = if (signingOut) {
                    "Đang đăng xuất"
                } else {
                    "Đăng xuất khỏi tài khoản TỚI"
                }
            },
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .background(
                        MaterialTheme.colorScheme.error.copy(alpha = 0.1f),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Logout,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(18.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = if (signingOut) "Đang đăng xuất…" else "Đăng xuất",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.error,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (signingOut) {
                        "Vui lòng chờ máy chủ xác nhận."
                    } else {
                        "Kết thúc phiên trên thiết bị này."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
            if (!signingOut) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = ToiBrand.Muted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
internal fun ToiAccountIconBadge(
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

/**
 * Scoped light TỚI scheme. Theme ownership stays in the design system; this
 * only maps the Material roles used by the account cards to sand/navy/coral.
 */
private val ToiAccountColorScheme = LightColorScheme.copy(
    // Filled actions carry white label text, so the primary is the 5.54:1
    // action coral, not the 3.10:1 vivid brand coral.
    primary = BrandCoralAction,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = BrandCoralInk,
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
