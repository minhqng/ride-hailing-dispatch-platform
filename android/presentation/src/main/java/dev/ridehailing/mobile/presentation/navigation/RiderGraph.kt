package dev.ridehailing.mobile.presentation.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.toRoute
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.presentation.chat.TripChatScreen
import dev.ridehailing.mobile.presentation.chat.TripChatViewModel
import dev.ridehailing.mobile.presentation.navigation.production.ProductionRiderOrange
import dev.ridehailing.mobile.presentation.navigation.production.ProductionRiderOrangeContainer
import dev.ridehailing.mobile.presentation.navigation.production.ProductionRootScaffold
import dev.ridehailing.mobile.presentation.navigation.production.ProductionTabSpec
import dev.ridehailing.mobile.presentation.navigation.production.RiderRootTabs
import dev.ridehailing.mobile.presentation.navigation.production.RiderTab
import dev.ridehailing.mobile.presentation.account.AccountProfileViewModel
import dev.ridehailing.mobile.presentation.rider.account.RiderAccountScreen
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripScreen
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreen
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipViewModel
import dev.ridehailing.mobile.presentation.rider.promotions.RiderPromotionsScreen
import dev.ridehailing.mobile.presentation.rider.tripcomplete.RiderTripCompleteScreen
import dev.ridehailing.mobile.presentation.rider.tripcomplete.RiderTripCompleteViewModel
import dev.ridehailing.mobile.presentation.toi.ToiAboutScreen

/**
 * Type-safe Rider navigation graph (D-W02-01).
 * Registers the five production TỚI v2 root tabs plus the canonical
 * RiderTrip detail destination and the RiderTripComplete post-trip receipt/
 * rating destination.
 * Invariant: Routes pass stable IDs only, never mutable domain aggregates (ARCH-RH-006).
 *
 * The RiderBooking destination receives its ViewModel factory downward from the
 * application composition root (F1 repair): the graph never reaches upward into
 * the container itself, it only accepts the narrow screen-level factory.
 *
 * Leader W4 glue: reuses D's RiderHome "Book a Ride" navigation seam
 * (onNavigateToBooking) without changing A's booking ownership, factory,
 * idempotency or reconciliation semantics.
 *
 * A-W05 binds the single canonical RiderTrip(tripId) destination to the real
 * active-trip screen: the graph accepts a narrow per-trip factory provider
 * downward (never reaches upward into the container) plus navigation seams
 * for booking and active-trip entry. No duplicate Rider destinations exist.
 *
 * N18: the graph exposes a top-level sign-out navigation seam. RiderHome only
 * signals after the auth owner confirmed logout; the application host pops the
 * whole Rider graph so a signed-out account cannot return with Back.
 *
 * TỚI v2 shell: every top-level tab is wrapped by the shared production
 * five-slot bottom bar. RiderTrip remains a detail destination without the
 * bar, so Back returns to the selected tab. Tab selection is a navigation
 * callback supplied by `:app`; the graph never owns a NavController.
 */
fun NavGraphBuilder.riderNavGraph(
    riderHomeViewModelFactory: dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel.Factory? = null,
    riderBookingViewModelFactory: RiderBookingViewModel.Factory? = null,
    activeTripViewModelFactoryProvider: ((String) -> RiderActiveTripViewModel.Factory)? = null,
    riderTripCompleteViewModelFactoryProvider: ((String) -> RiderTripCompleteViewModel.Factory)? = null,
    riderTripHistoryViewModelFactory: dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryViewModel.Factory? = null,
    riderMembershipViewModelFactory: RiderMembershipViewModel.Factory? = null,
    onNavigateToBooking: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToTripComplete: (String) -> Unit = {},
    onNavigateToHistory: () -> Unit = {},
    onNavigateToHome: () -> Unit = {},
    onNavigateToPromotions: () -> Unit = {},
    onNavigateToAccount: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    onNavigateToChat: (String) -> Unit = {},
    chatViewModelFactoryProvider: ((String) -> TripChatViewModel.Factory)? = null,
    profileViewModelFactory: AccountProfileViewModel.Factory? = null,
    onNavigateBack: () -> Unit = {},
    onSessionEnded: () -> Unit = {}
) {
    val onSelectTab: (RiderTab) -> Unit = { tab ->
        when (tab) {
            RiderTab.HOME -> onNavigateToHome()
            RiderTab.TRIPS -> onNavigateToHistory()
            RiderTab.BOOKING -> onNavigateToBooking()
            RiderTab.PROMOTIONS -> onNavigateToPromotions()
            RiderTab.ACCOUNT -> onNavigateToAccount()
        }
    }
    val onSelectSpec: (ProductionTabSpec) -> Unit = { spec ->
        RiderRootTabs.firstOrNull { it.slot == spec.slot }?.let(onSelectTab)
    }

    navigation<RiderGraph>(
        startDestination = RiderHome
    ) {
        composable<RiderHome> {
            ProductionRootScaffold(
                tabs = RiderRootTabs,
                selected = RiderTab.HOME,
                onSelect = onSelectSpec,
                accent = ProductionRiderOrange,
                accentContainer = ProductionRiderOrangeContainer
            ) {
                dev.ridehailing.mobile.presentation.rider.home.RiderHomeScreen(
                    viewModelFactory = riderHomeViewModelFactory,
                    onNavigateToBooking = onNavigateToBooking,
                    onNavigateToTrip = onNavigateToTrip,
                    onNavigateToHistory = onNavigateToHistory,
                    onNavigateToPromotions = onNavigateToPromotions,
                    onNavigateToAccount = onNavigateToAccount,
                    onSessionEnded = onSessionEnded
                )
            }
        }
        composable<RiderTripHistory> {
            ProductionRootScaffold(
                tabs = RiderRootTabs,
                selected = RiderTab.TRIPS,
                onSelect = onSelectSpec,
                accent = ProductionRiderOrange,
                accentContainer = ProductionRiderOrangeContainer
            ) {
                dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryScreen(
                    viewModelFactory = riderTripHistoryViewModelFactory,
                    onOpenTrip = onNavigateToTrip
                )
            }
        }
        composable<RiderBooking> {
            ProductionRootScaffold(
                tabs = RiderRootTabs,
                selected = RiderTab.BOOKING,
                onSelect = onSelectSpec,
                accent = ProductionRiderOrange,
                accentContainer = ProductionRiderOrangeContainer
            ) {
                RiderBookingScreen(
                    viewModelFactory = riderBookingViewModelFactory,
                    onNavigateToTrip = onNavigateToTrip,
                    onNavigateToHome = onNavigateToHome
                )
            }
        }
        composable<RiderPromotions> {
            ProductionRootScaffold(
                tabs = RiderRootTabs,
                selected = RiderTab.PROMOTIONS,
                onSelect = onSelectSpec,
                accent = ProductionRiderOrange,
                accentContainer = ProductionRiderOrangeContainer
            ) {
                RiderPromotionsScreen()
            }
        }
        composable<RiderAccount> {
            ProductionRootScaffold(
                tabs = RiderRootTabs,
                selected = RiderTab.ACCOUNT,
                onSelect = onSelectSpec,
                accent = ProductionRiderOrange,
                accentContainer = ProductionRiderOrangeContainer
            ) {
                RiderAccountScreen(
                    viewModelFactory = riderHomeViewModelFactory,
                    membershipViewModelFactory = riderMembershipViewModelFactory,
                    profileViewModelFactory = profileViewModelFactory,
                    onSessionEnded = onSessionEnded,
                    onNavigateToAbout = onNavigateToAbout
                )
            }
        }
        composable<RiderAbout> {
            ToiAboutScreen(onBack = onNavigateBack)
        }
        composable<RiderTrip> { backStackEntry ->
            val route = backStackEntry.toRoute<RiderTrip>()
            val factory = activeTripViewModelFactoryProvider?.invoke(route.tripId)
            RiderActiveTripScreen(
                viewModelFactory = factory,
                onNavigateToChat = onNavigateToChat,
                onNavigateBack = onNavigateBack,
                onRebook = onNavigateToBooking,
                onNavigateHome = onNavigateToHome,
                onTripCompleted = onNavigateToTripComplete
            )
        }
        composable<RiderTripComplete> { backStackEntry ->
            val route = backStackEntry.toRoute<RiderTripComplete>()
            val factory = riderTripCompleteViewModelFactoryProvider?.invoke(route.tripId)
            if (factory != null) {
                val viewModel = viewModel<RiderTripCompleteViewModel>(factory = factory)
                val state by viewModel.uiState.collectAsStateWithLifecycle()
                RiderTripCompleteScreen(
                    state = state,
                    onBack = onNavigateBack,
                    onRate = viewModel::onRate,
                    onViewHistory = onNavigateToHistory,
                    onBookAgain = onNavigateToBooking,
                    onRefreshPendingPayment = viewModel::refreshPendingPayment
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = "Hoá đơn chuyến đi: ${route.tripId}")
                }
            }
        }
        composable<TripChat> { backStackEntry ->
            val route = backStackEntry.toRoute<TripChat>()
            val factory = chatViewModelFactoryProvider?.invoke(route.tripId)
            if (factory != null) {
                TripChatScreen(
                    viewModel = viewModel(factory = factory),
                    onNavigateBack = onNavigateBack
                )
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = "Trip Chat: ${route.tripId}")
                }
            }
        }
    }
}
