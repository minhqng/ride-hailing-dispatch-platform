package dev.ridehailing.mobile.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.ridehailing.mobile.BuildConfig
import dev.ridehailing.mobile.RideHailingApp
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.di.AppContainer
import dev.ridehailing.mobile.di.DefaultAppContainer
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.chat.ChatSenderRole
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.chat.TripChatViewModel
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.navigation.AuthGraph
import dev.ridehailing.mobile.presentation.navigation.DriverGraph
import dev.ridehailing.mobile.presentation.navigation.DriverAbout
import dev.ridehailing.mobile.presentation.navigation.DriverHome
import dev.ridehailing.mobile.presentation.navigation.DriverOffer
import dev.ridehailing.mobile.presentation.navigation.RiderGraph
import dev.ridehailing.mobile.presentation.navigation.RiderAbout
import dev.ridehailing.mobile.presentation.navigation.RiderHome
import dev.ridehailing.mobile.presentation.navigation.Register
import dev.ridehailing.mobile.presentation.navigation.RootDestinationResolver
import dev.ridehailing.mobile.presentation.navigation.TripChat
import dev.ridehailing.mobile.presentation.navigation.authNavGraph
import dev.ridehailing.mobile.presentation.navigation.driverNavGraph
import dev.ridehailing.mobile.presentation.account.AccountProfileViewModel
import dev.ridehailing.mobile.presentation.navigation.production.DriverHomeMode
import dev.ridehailing.mobile.presentation.navigation.production.DriverTab
import dev.ridehailing.mobile.presentation.navigation.production.RiderTab
import dev.ridehailing.mobile.presentation.navigation.production.requestDriverHomeMode
import dev.ridehailing.mobile.presentation.navigation.production.requestFindRiderFocus
import dev.ridehailing.mobile.presentation.navigation.riderNavGraph
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipViewModel
import dev.ridehailing.mobile.presentation.rider.tripcomplete.RiderTripCompleteViewModel
import dev.ridehailing.mobile.presentation.navigation.RiderTrip
import dev.ridehailing.mobile.presentation.navigation.RiderTripComplete
import dev.ridehailing.mobile.presentation.startup.StartupRecoveryPlan
import dev.ridehailing.mobile.service.LocationForegroundService
import kotlinx.coroutines.launch

/**
 * Root navigation host in the application composition root (:app).
 * Registers type-safe AuthGraph, RiderGraph, and DriverGraph (D-W02-01).
 * Resolves start destination from authoritative [SessionState] via [RootDestinationResolver] (D-W02-02).
 */
@Composable
fun RideHailingNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    sessionState: SessionState = SessionState.Unauthenticated,
    startDestination: Any = RootDestinationResolver.resolve(sessionState),
    riderHomeViewModelFactory: dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel.Factory? = null,
    riderBookingViewModelFactory: RiderBookingViewModel.Factory? = null,
    activeTripViewModelFactoryProvider: ((String) -> RiderActiveTripViewModel.Factory)? = null,
    riderTripHistoryViewModelFactory: dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryViewModel.Factory? = null,
    appContainer: AppContainer? = null,
    startupPlan: StartupRecoveryPlan? = null,
    validateStartupPlan: (suspend (StartupRecoveryPlan) -> StartupRecoveryPlan)? = null,
    startupAlreadyApplied: Boolean? = null,
    onStartupApplied: () -> Unit = {},
    /**
     * Driver offer trip id delivered by the background offer notification
     * PendingIntent. Consumed only after the startup/session plan is applied and
     * the Driver graph is the active graph; authentication is never bypassed.
     */
    pendingOfferTripId: String? = null,
    onPendingOfferHandled: () -> Unit = {}
) {
    // Production consumption belongs to the retained ViewModel, so a new
    // process applies its fresh canonical result even with saved navigation.
    // Standalone hosts retain a saveable fallback for screen restoration.
    var savedStartupApplied by rememberSaveable { mutableStateOf(false) }
    val startupApplied = startupAlreadyApplied ?: savedStartupApplied
    var preparedPlan by remember(startupPlan) { mutableStateOf<StartupRecoveryPlan?>(null) }
    LaunchedEffect(startupPlan) {
        startupPlan?.let {
            // Once startup was applied, restore NavController first so the
            // current graph, rather than an obsolete initial Auth plan, can be
            // checked against the trusted session below.
            preparedPlan = if (startupApplied) it else validateStartupPlan?.invoke(it) ?: it
        }
    }
    if (startupPlan != null && preparedPlan == null) {
        CircularProgressIndicator()
        return
    }
    val context = LocalContext.current
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val container = remember(appContainer, context) {
        appContainer ?: (context.applicationContext as? RideHailingApp)?.container ?: DefaultAppContainer(
            context = context,
            // Never construct a default-carrying TransportConfig here. A bare
            // TransportConfig() used to hand the container the emulator endpoint, so a
            // release build could silently select http://10.0.2.2:8080/. The authoritative
            // value is the one baked into this variant's BuildConfig by the build script;
            // an unconfigured release now fails at build time instead.
            transportConfig = TransportConfig(
                gatewayBaseUrl = BuildConfig.GATEWAY_BASE_URL,
                isDebug = BuildConfig.DEBUG
            )
        )
    }

    // FCM token lifecycle: registration is best effort and never gates
    // navigation. The coordinator is owned by the process-retained container,
    // so Activity recreation reuses its in-process duplicate-token guard. A
    // cold start on an authenticated root registers once; login success
    // registers explicitly below. Failures stay silent (the token is never
    // logged) because FCM is a latency hint and canonical refetch is recovery.
    val pushCoordinator = container.pushTokenCoordinator
    val pushScope = rememberCoroutineScope()
    val initialRoot = preparedPlan?.rootGraph() ?: startDestination
    val startsAuthenticated = sessionState is SessionState.Authenticated ||
        initialRoot == RiderGraph || initialRoot == DriverGraph
    LaunchedEffect(pushCoordinator, startsAuthenticated) {
        if (pushCoordinator != null && startsAuthenticated) pushCoordinator.register()
    }

    // F-01: the coordinator belongs to the process-retained AppContainer
    // session, never to this composition. Activity recreation retains the
    // navigation ViewModels but rebuilds this host; resolving the same owner
    // keeps one collector, one local session and one FGS observation.
    val trackingCoordinator = container.driverTrackingSession.coordinator

    // Production FGS lifecycle (F-05): foreground-only, tied to authorized
    // tracking. Tracking starts only after backend GoOnline success with
    // permission/service prerequisites (ViewModel gates); FGS starts when
    // tracking is Running (foreground, eligible) and stops when tracking
    // leaves Running. No background start, no unrestricted background location.
    val trackingState by trackingCoordinator.trackingState.collectAsStateWithLifecycle()
    val serviceFailure by LocationForegroundService.startFailure.collectAsStateWithLifecycle()
    LaunchedEffect(serviceFailure) {
        serviceFailure?.let { failure ->
            val running = trackingCoordinator.trackingState.value as? TrackingState.Running
            if (running?.sessionId == failure.sessionId) trackingCoordinator.foregroundServiceFailed(failure.message)
        }
    }
    LaunchedEffect(trackingState) {
        when (foregroundTrackingAction(trackingState, LocationForegroundService.isServiceRunning.value)) {
            ForegroundTrackingAction.Start -> {
                try {
                    LocationForegroundService.start(context, (trackingState as TrackingState.Running).sessionId)
                } catch (error: Exception) {
                    trackingCoordinator.foregroundServiceFailed(
                        "Location foreground service could not start: ${error.message ?: "platform restriction"}")
                }
            }
            ForegroundTrackingAction.Stop -> {
                try {
                    LocationForegroundService.stop(context)
                } catch (_: Exception) {
                }
            }
            ForegroundTrackingAction.None -> Unit
        }
    }

    // TỚI v2 five-slot shell routing. Every top-level tab pops back to the
    // graph's start destination, so Back from any tab returns home and tabs
    // never accumulate an unbounded stack. RiderBooking is both the center
    // slot and the existing Rider home CTA target.
    val navigateRiderTab: (RiderTab) -> Unit = { tab ->
        navController.navigate(tab.route()) {
            popUpTo(RiderHome) { inclusive = false }
            launchSingleTop = true
        }
    }
    val navigateDriverTab: (DriverTab) -> Unit = { tab ->
        navController.navigate(tab.route()) {
            popUpTo(DriverHome) { inclusive = false }
            launchSingleTop = true
        }
        // "Tổng quan" and "Tìm khách" are the same DriverHome destination with
        // two presentations. Selecting one only records the mode and, for the
        // find workspace, scrolls the existing GoOnline card into view. No
        // dispatch mutation, tracking start or second Driver authority exists.
        val entry = navController.currentBackStackEntry
        if (entry?.destination?.hasRoute<DriverHome>() == true) {
            when (tab) {
                DriverTab.FIND_RIDER -> {
                    entry.requestDriverHomeMode(DriverHomeMode.FIND_RIDER)
                    entry.requestFindRiderFocus()
                }
                DriverTab.HOME -> entry.requestDriverHomeMode(DriverHomeMode.OVERVIEW)
                else -> Unit
            }
        }
    }

    // One Identity profile factory for both roles: the account tabs read and
    // edit the same authenticated account through the existing AuthRepository.
    val accountProfileViewModelFactory = AccountProfileViewModel.Factory(
        container.authRepository
    )

    NavHost(
        navController = navController,
        startDestination = preparedPlan?.rootGraph() ?: startDestination,
        modifier = modifier
    ) {
        authNavGraph(
            authRepository = container.authRepository,
            onLoginSuccess = { role ->
                // Register from the composition scope; the navigation below
                // never waits for the network result.
                pushScope.launch { pushCoordinator?.register() }
                when (role) {
                    UserRole.RIDER -> {
                        navController.navigate(RiderGraph) {
                            popUpTo(AuthGraph) { inclusive = true }
                        }
                        // A Driver offer deep link has no meaning for a Rider
                        // session; discard it rather than replaying it later.
                        onPendingOfferHandled()
                    }
                    UserRole.DRIVER -> {
                        navController.navigate(DriverGraph) {
                            popUpTo(AuthGraph) { inclusive = true }
                        }
                        // The notification arrived while unauthenticated. The
                        // Driver login has now established the graph, so the
                        // pending offer can be opened without bypassing auth.
                        pendingOfferTripId?.let { tripId ->
                            navController.navigate(DriverOffer(tripId)) {
                                launchSingleTop = true
                            }
                            onPendingOfferHandled()
                        }
                    }
                }
            },
            onNavigateToRegister = {
                navController.navigate(Register) { launchSingleTop = true }
            },
            onNavigateToLogin = {
                navController.popBackStack()
            }
        )
        riderNavGraph(
            riderHomeViewModelFactory = riderHomeViewModelFactory
                ?: dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel.Factory(
                    tripRepository = container.tripRepository,
                    recoveryPreferencesRepository = container.recoveryPreferencesRepository,
                    authRepository = container.authRepository,
                    scheduledRideRepository = container.scheduledRideRepository
                ),
            riderBookingViewModelFactory = riderBookingViewModelFactory,
            activeTripViewModelFactoryProvider = activeTripViewModelFactoryProvider
                ?: { tripId ->
                    RiderActiveTripViewModel.Factory(
                        tripId = tripId,
                        tripRepository = container.tripRepository,
                        recoveryPreferencesRepository = container.recoveryPreferencesRepository,
                        chatRepository = container.chatRepository,
                        routeRepository = container.routeRepository
                    )
                },
            riderTripCompleteViewModelFactoryProvider = { tripId ->
                RiderTripCompleteViewModel.Factory(
                    tripId = tripId,
                    tripRepository = container.tripRepository
                )
            },
            onNavigateToBooking = {
                navigateRiderTab(RiderTab.BOOKING)
            },
            onNavigateToTrip = { tripId ->
                navController.navigate(dev.ridehailing.mobile.presentation.navigation.RiderTrip(tripId))
            },
            onNavigateToTripComplete = { tripId ->
                // A server-confirmed COMPLETED trip moves to the post-trip
                // receipt/rating destination, and the finished active-trip
                // destination leaves the back stack so Back cannot re-open it.
                navController.navigate(RiderTripComplete(tripId)) {
                    popUpTo<RiderTrip> { inclusive = true }
                    launchSingleTop = true
                }
            },
            onNavigateToHistory = {
                navigateRiderTab(RiderTab.TRIPS)
            },
            onNavigateToHome = {
                navigateRiderTab(RiderTab.HOME)
            },
            onNavigateToPromotions = {
                navigateRiderTab(RiderTab.PROMOTIONS)
            },
            onNavigateToAccount = {
                navigateRiderTab(RiderTab.ACCOUNT)
            },
            onNavigateToAbout = {
                navController.navigate(RiderAbout)
            },
            onSessionEnded = {
                // Best effort before leaving the authenticated graph; DELETE
                // failure must not delay or block sign-out navigation.
                pushScope.launch { pushCoordinator?.unregister() }
                navController.navigate(AuthGraph) {
                    popUpTo(RiderGraph) { inclusive = true }
                }
            },
            riderTripHistoryViewModelFactory = riderTripHistoryViewModelFactory,
            riderMembershipViewModelFactory = RiderMembershipViewModel.Factory(
                container.membershipRepository
            ),
            profileViewModelFactory = accountProfileViewModelFactory,
            chatViewModelFactoryProvider = { tripId ->
                TripChatViewModel.Factory(
                    tripId = tripId,
                    viewerRole = ChatSenderRole.RIDER,
                    chatRepository = container.chatRepository
                )
            },
            onNavigateToChat = { tripId ->
                navController.navigate(TripChat(tripId))
            },
            onNavigateBack = {
                navController.popBackStack()
            }
        )
        driverNavGraph(
            driverHomeViewModelFactory = {
                viewModel(
                    factory = DriverHomeViewModel.provideFactory(
                        driverRepository = container.driverRepository,
                        driverLocationUploader = container.driverLocationUploader,
                        trackingCoordinator = trackingCoordinator,
                        sessionGrants = container.driverSessionGrants,
                        authRepository = container.authRepository,
                        // Same production object the offer destination uses; Home
                        // polls it while foreground-active and AVAILABLE/RESERVED so
                        // an incoming offer is discovered without a manual refresh.
                        driverOfferRepository = container.driverOfferRepository
                    )
                )
            },
            profileViewModelFactory = accountProfileViewModelFactory,
            onSessionEnded = {
                // Same best-effort teardown as the Rider graph.
                pushScope.launch { pushCoordinator?.unregister() }
                navController.navigate(AuthGraph) {
                    popUpTo(DriverGraph) { inclusive = true }
                }
            },
            // P1: production Location Services observation. Without this,
            // DriverHome can never learn the real OS toggle state and
            // canGoOnline stays unreachable on production builds.
            locationServicesChecker = container.locationServicesChecker,
            // D-W06-03: production Offer destination uses the real repository-bound
            // ViewModel. While the backend offer wire is unmapped, the repository
            // fails closed (Unavailable) and the screen surfaces honest Error state.
            driverOfferViewModelFactory = { _ ->
                viewModel(
                    factory = dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel.provideFactory(
                        driverOfferRepository = container.driverOfferRepository,
                        acceptCommands = container.driverAcceptCommands,
                        acceptContextRepository = container.driverAcceptContextRepository,
                        offerAuthority = container.driverOfferAuthority,
                        // Canonical Trip read for the card's published fare and
                        // coordinates only; offer identity and the deadline stay
                        // with the offer authority above.
                        tripRepository = container.tripRepository
                    )
                )
            },
            driverTripViewModelFactory = { tripId ->
                viewModel(
                    factory = dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel.provideFactory(
                        tripId = tripId,
                        tripRepository = container.tripRepository,
                        driverRepository = container.driverRepository,
                        trackingCoordinator = trackingCoordinator,
                        sessionGrants = container.driverSessionGrants,
                        chatRepository = container.chatRepository,
                        routeRepository = container.routeRepository
                    )
                )
            },
            onNavigateToTrip = { tripId ->
                navController.navigate(dev.ridehailing.mobile.presentation.navigation.DriverTrip(tripId))
            },
            chatViewModelFactoryProvider = { tripId ->
                TripChatViewModel.Factory(
                    tripId = tripId,
                    viewerRole = ChatSenderRole.DRIVER,
                    chatRepository = container.chatRepository
                )
            },
            onNavigateToChat = { tripId ->
                navController.navigate(TripChat(tripId))
            },
            onNavigateToOffer = {
                // Home and the notification deep link can discover the same
                // offer in the same resume. Never stack a second offer screen
                // when the existing destination is already on top.
                if (navController.currentBackStackEntry?.destination?.hasRoute<DriverOffer>() != true) {
                    navController.navigate(DriverOffer("current"))
                }
            },
            onNavigateToHome = {
                navigateDriverTab(DriverTab.HOME)
            },
            onNavigateToTrips = {
                navigateDriverTab(DriverTab.TRIPS)
            },
            onNavigateToIncome = {
                navigateDriverTab(DriverTab.INCOME)
            },
            onNavigateToAccount = {
                navigateDriverTab(DriverTab.ACCOUNT)
            },
            onNavigateToAbout = {
                navController.navigate(DriverAbout)
            },
            onFindRider = {
                navigateDriverTab(DriverTab.FIND_RIDER)
            },
            onNavigateBack = {
                navController.popBackStack()
            }
        )
    }

    LaunchedEffect(preparedPlan) {
        val plan = preparedPlan ?: return@LaunchedEffect
        // Recheck after composition and immediately before applying navigation.
        // No suspended resource fetch or business command follows this check.
        val currentHierarchy = navController.currentBackStackEntry?.destination?.hierarchy
        val currentGraph = when {
            currentHierarchy?.any { it.hasRoute<AuthGraph>() } == true -> AuthGraph
            currentHierarchy?.any { it.hasRoute<RiderGraph>() } == true -> RiderGraph
            currentHierarchy?.any { it.hasRoute<DriverGraph>() } == true -> DriverGraph
            else -> null
        }
        val candidate = startupPlanForNavigation(plan, startupApplied, currentGraph)
        val currentPlan = validateStartupPlan?.invoke(candidate) ?: candidate
        startupNavigationTargets(currentPlan, startupApplied, currentGraph).forEach { target ->
            navController.navigate(target) {
                if (target !is RiderTrip) {
                    popUpTo(navController.graph.id) { inclusive = true }
                }
                launchSingleTop = true
            }
        }
        savedStartupApplied = true
        onStartupApplied()
    }

    // Minimal Driver-offer deep-link hook. NotificationRouteCoordinator still
    // defers Driver routing (DRIVER_ROUTING_DEFERRED), so this routes the
    // trusted in-app PendingIntent extra only after startup has been applied
    // and only inside the authenticated Driver graph. AuthGraph keeps the id
    // pending for a Driver login; a Rider session discards it.
    LaunchedEffect(pendingOfferTripId, startupApplied, currentBackStackEntry) {
        val tripId = pendingOfferTripId ?: return@LaunchedEffect
        if (!startupApplied) return@LaunchedEffect
        val hierarchy = currentBackStackEntry?.destination?.hierarchy ?: return@LaunchedEffect
        // Never bypass authentication: wait for the login callback.
        if (hierarchy.any { it.hasRoute<AuthGraph>() }) return@LaunchedEffect
        if (hierarchy.any { it.hasRoute<RiderGraph>() }) {
            onPendingOfferHandled()
            return@LaunchedEffect
        }
        if (hierarchy.none { it.hasRoute<DriverGraph>() }) return@LaunchedEffect
        // Home's own foreground discovery may have opened the offer first.
        // Consume the deep link without stacking a duplicate destination, but
        // still move to a different offer if the visible screen is for another.
        if (hierarchy.any { it.hasRoute<DriverOffer>() }) {
            val shownTripId = runCatching {
                currentBackStackEntry?.toRoute<DriverOffer>()?.tripId
            }.getOrNull()
            if (shownTripId == null || shownTripId == tripId || shownTripId == "current") {
                onPendingOfferHandled()
                return@LaunchedEffect
            }
        }
        navController.navigate(DriverOffer(tripId)) { launchSingleTop = true }
        onPendingOfferHandled()
    }
}

internal enum class ForegroundTrackingAction { Start, Stop, None }

/**
 * Authoritative mapping from tracking runtime state to the foreground
 * service. A still-Running service is never started twice after Activity
 * recreation, and a non-running tracking session always releases a service
 * that outlived it.
 */
internal fun foregroundTrackingAction(
    state: TrackingState,
    serviceRunning: Boolean
): ForegroundTrackingAction = when (state) {
    is TrackingState.Running -> if (serviceRunning) ForegroundTrackingAction.None else ForegroundTrackingAction.Start
    is TrackingState.Starting -> ForegroundTrackingAction.None
    is TrackingState.Stopped,
    is TrackingState.Stopping,
    is TrackingState.Error,
    is TrackingState.RecoveryRequired ->
        if (serviceRunning) ForegroundTrackingAction.Stop else ForegroundTrackingAction.None
}
