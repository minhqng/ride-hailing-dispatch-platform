package dev.ridehailing.mobile.presentation.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.toRoute
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.presentation.chat.TripChatScreen
import dev.ridehailing.mobile.presentation.chat.TripChatViewModel
import dev.ridehailing.mobile.presentation.account.AccountProfileViewModel
import dev.ridehailing.mobile.presentation.driver.account.DriverAccountScreen
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeScreen
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.driver.income.DriverIncomeScreen
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferScreen
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripScreen
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel
import dev.ridehailing.mobile.presentation.driver.trips.DriverTripsScreen
import dev.ridehailing.mobile.presentation.navigation.production.DriverHomeMode
import dev.ridehailing.mobile.presentation.navigation.production.DriverRootTabs
import dev.ridehailing.mobile.presentation.navigation.production.DriverTab
import dev.ridehailing.mobile.presentation.navigation.production.driverHomeMode
import dev.ridehailing.mobile.presentation.navigation.production.requestDriverHomeMode
import dev.ridehailing.mobile.presentation.navigation.production.DRIVER_HOME_MODE_KEY
import dev.ridehailing.mobile.presentation.navigation.production.FIND_RIDER_REQUEST_KEY
import dev.ridehailing.mobile.presentation.navigation.production.ProductionRootScaffold
import dev.ridehailing.mobile.presentation.navigation.production.ProductionTabSpec
import dev.ridehailing.mobile.presentation.toi.ToiAboutScreen

/**
 * Type-safe Driver navigation graph (D-W02-01, D-W10-01).
 * Registers the five production TỚI v2 driver root tabs plus DriverOffer,
 * DriverTrip, and TripDetail destinations.
 * Invariant: Routes pass stable IDs only, never mutable domain aggregates (ARCH-RH-006).
 *
 * P1: the production [LocationServicesChecker] is supplied by `:app` so
 * DriverHome re-observes the real OS Location Services state on resume.
 * Null (tests/previews) preserves the previous behavior: no auto-observation.
 *
 * D-W06-03: production DriverOffer destination constructs the real
 * [DriverOfferViewModel] via [driverOfferViewModelFactory].
 *
 * D-W10-01 / D-W10-05: production DriverTrip destination constructs real
 * [DriverTripViewModel] via [driverTripViewModelFactory].
 *
 * TỚI v2 shell: every top-level driver tab is wrapped by the shared production
 * five-slot bottom bar. The center "Tìm khách" slot is an action that returns
 * to DriverHome and focuses the existing GoOnline card; it is not a second
 * dispatch authority. Offer/Trip detail destinations keep their existing
 * behavior and hide the bar.
 */
fun NavGraphBuilder.driverNavGraph(
    driverHomeViewModelFactory: @Composable () -> DriverHomeViewModel,
    locationServicesChecker: LocationServicesChecker? = null,
    driverOfferViewModelFactory: (@Composable (String) -> DriverOfferViewModel)? = null,
    driverTripViewModelFactory: (@Composable (String) -> DriverTripViewModel)? = null,
    chatViewModelFactoryProvider: ((String) -> TripChatViewModel.Factory)? = null,
    profileViewModelFactory: AccountProfileViewModel.Factory? = null,
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToChat: (String) -> Unit = {},
    onNavigateToOffer: () -> Unit = {},
    onNavigateToHome: () -> Unit = {},
    onNavigateToTrips: () -> Unit = {},
    onNavigateToIncome: () -> Unit = {},
    onNavigateToAccount: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    onFindRider: () -> Unit = {},
    onSessionEnded: () -> Unit = {},
    onNavigateBack: () -> Unit = {}
) {
    val onSelectTab: (DriverTab) -> Unit = { tab ->
        when (tab) {
            DriverTab.HOME -> onNavigateToHome()
            DriverTab.TRIPS -> onNavigateToTrips()
            DriverTab.FIND_RIDER -> onFindRider()
            DriverTab.INCOME -> onNavigateToIncome()
            DriverTab.ACCOUNT -> onNavigateToAccount()
        }
    }
    val onSelectSpec: (ProductionTabSpec) -> Unit = { spec ->
        DriverRootTabs.firstOrNull { it.slot == spec.slot }?.let(onSelectTab)
    }

    navigation<DriverGraph>(
        startDestination = DriverHome
    ) {
        composable<DriverHome> { backStackEntry ->
            val findRiderRequest by backStackEntry.savedStateHandle
                .getStateFlow(FIND_RIDER_REQUEST_KEY, 0)
                .collectAsStateWithLifecycle()
            // One destination, one DriverHomeViewModel, one dispatch pipeline.
            // The "Tìm khách" slot only selects which workspace this screen
            // presents; it never mutates Driver state, starts tracking or
            // accepts a trip.
            val mode by backStackEntry.savedStateHandle
                .getStateFlow(DRIVER_HOME_MODE_KEY, backStackEntry.driverHomeMode().name)
                .collectAsStateWithLifecycle()
            val presentation = DriverHomeMode.entries
                .firstOrNull { it.name == mode } ?: DriverHomeMode.OVERVIEW
            ProductionRootScaffold(
                tabs = DriverRootTabs,
                selected = if (presentation == DriverHomeMode.FIND_RIDER) {
                    DriverTab.FIND_RIDER
                } else {
                    DriverTab.HOME
                },
                onSelect = onSelectSpec
            ) {
                DriverHomeScreen(
                    viewModel = driverHomeViewModelFactory(),
                    locationServicesChecker = locationServicesChecker,
                    onSessionEnded = onSessionEnded,
                    onNavigateToTrip = onNavigateToTrip,
                    onNavigateToOffer = onNavigateToOffer,
                    findRiderRequest = findRiderRequest,
                    onFindRiderRequestHandled = {
                        backStackEntry.savedStateHandle[FIND_RIDER_REQUEST_KEY] = 0
                    },
                    presentation = presentation,
                    onOpenFindRider = {
                        backStackEntry.requestDriverHomeMode(DriverHomeMode.FIND_RIDER)
                    },
                    onOpenOverview = {
                        backStackEntry.requestDriverHomeMode(DriverHomeMode.OVERVIEW)
                    },
                    onNavigateToIncome = onNavigateToIncome
                )
            }
        }
        composable<DriverTrips> {
            ProductionRootScaffold(
                tabs = DriverRootTabs,
                selected = DriverTab.TRIPS,
                onSelect = onSelectSpec
            ) {
                DriverTripsScreen(
                    viewModel = driverHomeViewModelFactory(),
                    onNavigateToTrip = onNavigateToTrip
                )
            }
        }
        composable<DriverIncome> {
            ProductionRootScaffold(
                tabs = DriverRootTabs,
                selected = DriverTab.INCOME,
                onSelect = onSelectSpec
            ) {
                DriverIncomeScreen(viewModel = driverHomeViewModelFactory())
            }
        }
        composable<DriverAccount> {
            ProductionRootScaffold(
                tabs = DriverRootTabs,
                selected = DriverTab.ACCOUNT,
                onSelect = onSelectSpec
            ) {
                DriverAccountScreen(
                    viewModel = driverHomeViewModelFactory(),
                    onSessionEnded = onSessionEnded,
                    profileViewModelFactory = profileViewModelFactory,
                    onNavigateToAbout = onNavigateToAbout,
                    locationServicesChecker = locationServicesChecker
                )
            }
        }
        composable<DriverAbout> {
            ToiAboutScreen(onBack = onNavigateBack)
        }
        composable<DriverOffer> { backStackEntry ->
            val route = backStackEntry.toRoute<DriverOffer>()
            val factory = driverOfferViewModelFactory
            if (factory != null) {
                // An explicit pop keeps the offer destination's own exit path
                // (terminal/superseded offer hands the foreground back so Driver
                // Home's single discovery loop can resume) on the same callback
                // the back control already uses, instead of relying on the
                // Activity dispatcher.
                DriverOfferScreen(
                    viewModel = factory(route.tripId),
                    onNavigateBack = onNavigateBack
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "Driver Offer: ${route.tripId}")
                }
            }
        }
        composable<DriverTrip> { backStackEntry ->
            val route = backStackEntry.toRoute<DriverTrip>()
            val factory = driverTripViewModelFactory
            if (factory != null) {
                DriverTripScreen(
                    viewModel = factory(route.tripId),
                    onNavigateBack = onNavigateBack,
                    onNavigateHome = onNavigateToHome,
                    onNavigateToChat = onNavigateToChat
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "Driver Trip: ${route.tripId}")
                }
            }
        }
        composable<TripDetail> { backStackEntry ->
            val route = backStackEntry.toRoute<TripDetail>()
            TripDetailContent(route.tripId)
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
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "Trip Chat: ${route.tripId}")
                }
            }
        }
    }
}

/** Existing detail destination content; no Trip authority is inferred from the route. */
@androidx.compose.runtime.Composable
internal fun TripDetailContent(tripId: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = "Trip Detail: $tripId")
    }
}
