package dev.ridehailing.mobile.presentation.toi

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendClient
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendException
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendGeo
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendNearbyDrivers
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendOffer
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendQuote
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTrip
import dev.ridehailing.mobile.presentation.toi.backend.isValidToiPickupPin
import dev.ridehailing.mobile.presentation.toi.backend.toiOfferSecondsRemaining
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoute
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingClient
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingMode
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Every destination reachable inside the debug TỚI demo. */
enum class ToiDemoScreen {
    RiderHome,
    DestinationSearch,
    BookingConfirm,
    Matching,
    ActiveTrip,
    TripComplete,
    TripHistory,
    Promotions,
    Account,
    DriverHome,
    DriverOffer,
    DriverPickup,
    DriverInTrip,
    DriverComplete,
    DriverTrips,
    DriverIncome,
    DriverAccount,
}

enum class ToiRole { Rider, Driver }

enum class ToiTripStage { Idle, Searching, DriverAssigned, ArrivedPickup, InTrip, Completed }

/** Routing lifecycle for the demo map polyline. */
enum class ToiRouteState { Idle, Loading, Ready, Fallback }

/**
 * Pure TripState -> demo stage mapping. MATCHING and DRIVER_RESERVED are still
 * pre-accept, so the rider keeps seeing the searching state; READY_TO_START is
 * the server's pre-start state after payment authorization.
 */
internal fun mapBackendTripStage(state: String?): ToiTripStage =
    when (state?.trim()?.uppercase(Locale.US)) {
        "MATCHING", "DRIVER_RESERVED" -> ToiTripStage.Searching
        "DRIVER_ACCEPTED" -> ToiTripStage.DriverAssigned
        "READY_TO_START" -> ToiTripStage.ArrivedPickup
        "IN_PROGRESS" -> ToiTripStage.InTrip
        "COMPLETED" -> ToiTripStage.Completed
        "CANCELLED", "MATCH_FAILED" -> ToiTripStage.Idle
        "RECOVERING" -> ToiTripStage.DriverAssigned
        else -> ToiTripStage.Idle
    }

internal data class ToiRouteResolution(
    val points: List<GeoPoint>,
    val distanceKm: Double,
    val durationSeconds: Double,
    val state: ToiRouteState,
    val source: String,
)

/**
 * Pure decision used by [ToiDemoState.refreshRoute]: a failed Valhalla call
 * keeps whatever geometry is already on screen and only flags the fallback.
 */
internal fun resolveToiRoute(
    fallbackRoute: List<GeoPoint>,
    fallbackDistanceKm: Double,
    fallbackDurationSeconds: Double,
    result: Result<ToiRoute>,
): ToiRouteResolution = result.fold(
    onSuccess = { routed ->
        ToiRouteResolution(
            points = routed.points,
            distanceKm = routed.distanceKm,
            durationSeconds = routed.durationSeconds,
            state = ToiRouteState.Ready,
            source = "valhalla",
        )
    },
    onFailure = {
        ToiRouteResolution(
            points = fallbackRoute,
            distanceKm = fallbackDistanceKm,
            durationSeconds = fallbackDurationSeconds,
            state = ToiRouteState.Fallback,
            source = "demo",
        )
    },
)

/** Lifecycle of the advisory booking quote. `Fallback` means "use local fare". */
enum class ToiQuoteState { Idle, Loading, Ready, Fallback }

/** Validated quote fields safe to render; never a reservation or price lock. */
data class ToiQuotePreview(
    val amountMinor: Long,
    val currency: String,
    val distanceKm: Double,
    val etaMinutes: Int,
    val priceVersion: String? = null,
)

/** Rejects a malformed quote so the screen keeps its local estimate. */
internal fun toiQuotePreview(quote: ToiBackendQuote): ToiQuotePreview? {
    if (quote.fare.amountMinor <= 0L) return null
    if (quote.fare.currency.isBlank()) return null
    if (!quote.distanceKm.isFinite() || quote.distanceKm < 0.0) return null
    if (quote.etaMinutes < 0) return null
    return ToiQuotePreview(
        amountMinor = quote.fare.amountMinor,
        currency = quote.fare.currency,
        distanceKm = quote.distanceKm,
        etaMinutes = quote.etaMinutes,
        priceVersion = quote.fare.priceVersion,
    )
}

internal fun toiQuoteDistanceLabel(preview: ToiQuotePreview): String =
    String.format(Locale.US, "%.1f km", preview.distanceKm)

internal fun toiQuoteEtaLabel(preview: ToiQuotePreview): String =
    "${preview.etaMinutes} phút"

internal fun toiQuoteFareLabel(preview: ToiQuotePreview): String =
    if (preview.currency.equals("VND", ignoreCase = true)) {
        formatVnd(preview.amountMinor)
    } else {
        "${preview.amountMinor} ${preview.currency}"
    }

/**
 * Anonymous advisory label. Known server buckets are rendered verbatim so an
 * unknown or hostile field can never leak driver identity into the UI.
 */
internal fun toiNearbyAdvisoryLabel(response: ToiBackendNearbyDrivers): String? {
    val bucket = response.countBucket?.trim()?.lowercase(Locale.US)
    return when (bucket) {
        null, "", "0" -> null
        "fewer-than-3" -> "1–2 tài xế gần đây"
        "3-5" -> "3–5 tài xế gần đây"
        "6-10" -> "6–10 tài xế gần đây"
        "11-20" -> "11–20 tài xế gần đây"
        "21-50" -> "21–50 tài xế gần đây"
        "51+" -> "Trên 50 tài xế gần đây"
        else -> {
            val total = response.cells.sumOf { it.count.coerceAtLeast(0) }
            total.takeIf { it > 0 }?.let { "$it tài xế gần đây" }
        }
    }
}

/**
 * Routing base for the Gateway that already serves the demo's Trip/Driver
 * calls. A physical-device launch with `gateway=http://127.0.0.1:8080`
 * therefore routes through `http://127.0.0.1:8080/routing`, while the
 * emulator's `10.0.2.2` gateway keeps `http://10.0.2.2:8080/routing`.
 */
internal fun toiGatewayRoutingBaseUrl(gateway: String): String {
    val normalized = gateway.trim().trimEnd('/')
    return if (normalized.endsWith("/routing")) normalized else "$normalized/routing"
}

/**
 * Resolves the routing base URL once, before the demo state is remembered:
 * explicit launch override > backend gateway > mode default. An explicit
 * direct-Valhalla URL is honored only in [ToiRoutingMode.LocalValhalla];
 * Gateway mode always targets `/routing` so it cannot silently bypass auth.
 */
internal fun toiRoutingBaseUrl(
    gateway: String? = null,
    explicitBaseUrl: String? = null,
    mode: ToiRoutingMode = ToiRoutingMode.Gateway,
): String {
    val explicit = explicitBaseUrl
        ?.trim()
        ?.trimEnd('/')
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    if (mode == ToiRoutingMode.LocalValhalla) {
        return explicit ?: ToiRoutingClient.DEFAULT_VALHALLA_BASE_URL
    }
    if (explicit != null) {
        return if (explicit.endsWith("/routing")) explicit else "$explicit/routing"
    }
    val host = gateway
        ?.trim()
        ?.trimEnd('/')
        ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        ?: return ToiRoutingClient.DEFAULT_BASE_URL
    return toiGatewayRoutingBaseUrl(host)
}

/**
 * Selects the JWT that matches the active demo role. A partial session is
 * local-only, so it never supplies a Gateway token.
 */
internal fun toiActiveRoutingToken(
    role: ToiRole,
    session: ToiBackendSession?,
): String? {
    if (session == null || !session.isConfigured) return null
    val token = when (role) {
        ToiRole.Rider -> session.riderToken
        ToiRole.Driver -> session.driverToken
    }
    return token.trim().takeIf { it.isNotEmpty() }
}

data class ToiServiceOption(
    val title: String,
    val baseFare: Long,
    val eta: String,
    val blurb: String,
)

data class ToiPlace(
    val title: String,
    val subtitle: String,
    val distanceKm: Double,
)

data class ToiTripRecord(
    val id: Long,
    val pickup: String,
    val dropoff: String,
    val fare: Long,
    val serviceTitle: String,
    val driverName: String,
    val whenLabel: String,
    val completed: Boolean = true,
    val paymentMethod: String = "Tiền mặt",
    val tip: Long = 0L,
    val rating: Int = 0,
    val discount: Long = 0L,
)

object ToiDemoCatalog {
    val services = listOf(
        ToiServiceOption(
            title = "Xe máy",
            baseFare = 25_000L,
            eta = "2 phút",
            blurb = "Nhanh, tiết kiệm",
        ),
        ToiServiceOption(
            title = "Ô tô",
            baseFare = 55_000L,
            eta = "4 phút",
            blurb = "Máy lạnh, thoải mái",
        ),
        ToiServiceOption(
            title = "Xe lớn",
            baseFare = 85_000L,
            eta = "6 phút",
            blurb = "Nhóm đông, nhiều hành lý",
        ),
    )

    val savedPlaces = listOf(
        ToiPlace("Văn phòng", "123 Phố Huế, Quận Hai Bà Trưng", 3.2),
        ToiPlace("Nhà", "Tây Hồ, Quận Tây Hồ", 6.8),
    )

    val recentPlaces = listOf(
        ToiPlace("Lotte Center Hà Nội", "Ba Đình", 4.3),
        ToiPlace("Hồ Hoàn Kiếm", "Hoàn Kiếm", 0.9),
        ToiPlace("Sân bay Nội Bài", "Sóc Sơn", 24.5),
        ToiPlace("Nhà hát Lớn Hà Nội", "Hoàn Kiếm", 1.6),
        ToiPlace("Phố cổ Hà Nội", "Hoàn Kiếm", 0.8),
        ToiPlace("Hồ Tây", "Tây Hồ", 6.8),
    )

    val nearbySuggestions = listOf(
        ToiPlace("Lotte Center Hà Nội", "Ba Đình · 4,3 km", 4.3),
        ToiPlace("Hồ Hoàn Kiếm", "Hoàn Kiếm · 0,9 km", 0.9),
        ToiPlace("Sân bay Nội Bài", "Sóc Sơn · 24,5 km", 24.5),
        ToiPlace("Nhà hát Lớn Hà Nội", "Hoàn Kiếm · 1,6 km", 1.6),
        ToiPlace("Phố cổ Hà Nội", "Hoàn Kiếm · 0,8 km", 0.8),
    )

    val paymentMethods = listOf("Tiền mặt", "Thẻ ngân hàng", "Ví TỚI")
}

fun formatVnd(amount: Long): String {
    val formatted = NumberFormat.getIntegerInstance(Locale("vi", "VN")).format(amount)
    return formatted.replace('.', '.') + "đ"
}

/**
 * Single source of truth for the debug demo. Buttons in every screen mutate this
 * object; the host recomposes on [screen]. No production code depends on it.
 *
 * When a [ToiBackendSession] with both tokens is supplied, rider/driver actions
 * call the real Trip/Driver services through the Gateway. Without tokens every
 * action stays on the original synthetic demo path.
 *
 * Routing uses the same Gateway (`<gateway>/routing`) with the active role's
 * JWT; [routingBaseUrl] and [routingMode] override that for physical devices or
 * an explicit local Valhalla stack. Routing failures keep the bundled polyline.
 */
@Stable
class ToiDemoState(
    routingClient: ToiRoutingClient? = null,
    backendSession: ToiBackendSession? = null,
    private val scope: CoroutineScope? = null,
    routingBaseUrl: String? = null,
    routingMode: ToiRoutingMode = ToiRoutingMode.Gateway,
    backendClient: ToiBackendClient? = null,
) {
    private val routingSession: ToiBackendSession? = backendSession
        ?.takeIf { it.isConfigured }

    private val backend: ToiBackendClient? = when {
        routingSession == null -> null
        backendClient != null -> backendClient
        else -> ToiBackendClient(routingSession)
    }

    /**
     * Built once from the launch configuration, never per recomposition. The
     * bearer token stays per call so switching Rider/Driver does not rebuild
     * the client; [toiActiveRoutingToken] picks the matching JWT.
     */
    private val routingClient: ToiRoutingClient = routingClient ?: ToiRoutingClient(
        baseUrl = toiRoutingBaseUrl(
            gateway = routingSession?.gateway,
            explicitBaseUrl = routingBaseUrl,
            mode = routingMode,
        ),
        mode = routingMode,
    )

    private val fallbackScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    private fun workScope(): CoroutineScope = scope ?: fallbackScope

    /** True only when both Rider and Driver tokens were injected. */
    val isBackend: Boolean
        get() = backend != null

    var screen by mutableStateOf(ToiDemoScreen.RiderHome)
        private set
    var role by mutableStateOf(ToiRole.Rider)
        private set

    var selectedServiceIndex by mutableIntStateOf(1)
        private set
    var paymentMethod by mutableStateOf(ToiDemoCatalog.paymentMethods.first())
        private set
    var promoApplied by mutableStateOf(false)
        private set

    var pickupLabel by mutableStateOf(ToiDemoData.PICKUP_LABEL)
        private set
    var dropoffLabel by mutableStateOf(ToiDemoData.DROPOFF_LABEL)
        private set
    var distanceKm by mutableStateOf(4.3)
        private set

    var route by mutableStateOf(ToiDemoData.route)
        private set
    var routeDistanceKm by mutableStateOf(distanceKm)
        private set
    var routeDurationSeconds by mutableStateOf(0.0)
        private set
    var routeState by mutableStateOf(ToiRouteState.Idle)
        private set
    var routeSource by mutableStateOf("demo")
        private set

    private var routeRequestInFlight = false

    /** Advisory quote shown on BookingConfirm; null means "use local fare". */
    var quoteState by mutableStateOf(ToiQuoteState.Idle)
        private set
    var quotePreview by mutableStateOf<ToiQuotePreview?>(null)
        private set
    private var quoteRequestInFlight = false

    /** Anonymous nearby advisory on RiderHome; null hides the chip. */
    var nearbyAdvisory by mutableStateOf<String?>(null)
        private set
    private var nearbyRequestInFlight = false
    private var nearbySuppressed = false
    private var nearbyLastKey: String? = null

    var tripStage by mutableStateOf(ToiTripStage.Idle)
        private set
    var driverOnline by mutableStateOf(true)
        private set
    var driverIncomeToday by mutableLongStateOf(1_250_000L)
        private set
    var driverTripsToday by mutableIntStateOf(12)
        private set

    /** Latest rider feedback; shared with the driver receipt and income. */
    var lastTip by mutableLongStateOf(0L)
        private set
    var lastRating by mutableIntStateOf(0)
        private set
    var lastPaymentMethod by mutableStateOf(ToiDemoCatalog.paymentMethods.first())
        private set
    var driverRating by mutableStateOf(4.9)
        private set
    var driverRatingCount by mutableIntStateOf(128)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    // ---------------------------------------------------------------------
    // Backend-backed state. All fields stay empty in local demo mode.
    // ---------------------------------------------------------------------

    /** Raw TripState from the latest snapshot (MATCHING, READY_TO_START, ...). */
    var backendStage by mutableStateOf<String?>(null)
        private set

    /** Human-readable live status shown instead of synthetic animations. */
    var backendStatus by mutableStateOf<String?>(null)
        private set

    var backendTrip by mutableStateOf<ToiBackendTrip?>(null)
        private set
    var backendTripId by mutableStateOf<String?>(null)
        private set
    var backendOffer by mutableStateOf<ToiBackendOffer?>(null)
        private set
    var backendError by mutableStateOf<String?>(null)
        private set

    /** Rider-visible pickup PIN; never rendered on the driver screens. */
    var pickupPin by mutableStateOf<String?>(null)
        private set
    var pinExpiresAt by mutableStateOf<String?>(null)
        private set
    var pinVerified by mutableStateOf(false)
        private set

    /** True while an accept/start/complete/online command is in flight. */
    var backendBusy by mutableStateOf(false)
        private set
    var pinVerifying by mutableStateOf(false)
        private set

    /** Read-only aliases for the launch/backend contract. */
    val backendVersion: Long
        get() = backendTrip?.statusVersion ?: 0L
    val backendReservationId: String?
        get() = backendTrip?.reservationId
    val backendMatchingRound: Int
        get() = backendTrip?.matchingRound ?: 0
    val pickupChallengeId: String?
        get() = backendTrip?.pickupChallengeId

    private var backendGeneration = 0
    private var bookingIdempotencyKey = UUID.randomUUID().toString()
    private var cancelAfterBookingGeneration: Int? = null
    private var pollJob: Job? = null
    private var pinJob: Job? = null
    private var pinChallengeId: String? = null
    private var completionRecordedTripId: String? = null

    val history = mutableStateListOf(
        ToiTripRecord(
            id = 1L,
            pickup = "Hồ Hoàn Kiếm, Quận Hoàn Kiếm",
            dropoff = "Lotte Center, Quận Ba Đình",
            fare = 55_000L,
            serviceTitle = "Ô tô",
            driverName = "Nguyễn Minh",
            whenLabel = "Hôm nay · 09:12",
        ),
        ToiTripRecord(
            id = 2L,
            pickup = "123 Phố Huế, Quận Hai Bà Trưng",
            dropoff = "Tây Hồ, Quận Tây Hồ",
            fare = 85_000L,
            serviceTitle = "Xe lớn",
            driverName = "Trần Hà",
            whenLabel = "Hôm qua · 18:40",
        ),
        ToiTripRecord(
            id = 3L,
            pickup = "Lotte Center, Quận Ba Đình",
            dropoff = "Hồ Hoàn Kiếm, Quận Hoàn Kiếm",
            fare = 25_000L,
            serviceTitle = "Xe máy",
            driverName = "Lê Phúc",
            whenLabel = "22/11 · 07:35",
        ),
    )

    val selectedService: ToiServiceOption
        get() = ToiDemoCatalog.services[selectedServiceIndex]

    val fareAmount: Long
        get() {
            val base = selectedService.baseFare
            return if (promoApplied) (base * 0.8).toLong() else base
        }

    val fareLabel: String
        get() = formatVnd(fareAmount)

    /** Advisory quote labels; all null until a valid backend quote arrives. */
    val quoteFareLabel: String?
        get() = quotePreview?.let(::toiQuoteFareLabel)
    val quoteDistanceLabel: String?
        get() = quotePreview?.let(::toiQuoteDistanceLabel)
    val quoteEtaLabel: String?
        get() = quotePreview?.let(::toiQuoteEtaLabel)

    /** Assigned pickup from the backend snapshot when one exists. */
    val driverPickupLabel: String
        get() = backendTrip?.pickup?.let(::formatBackendPoint) ?: pickupLabel

    /** Assigned dropoff from the backend snapshot when one exists. */
    val driverDropoffLabel: String
        get() = backendTrip?.dropoff?.let(::formatBackendPoint) ?: dropoffLabel

    /** Countdown for the current offer; 0 until a real offer is loaded. */
    fun backendOfferSecondsRemaining(): Int {
        val offer = backendOffer ?: return 0
        return toiOfferSecondsRemaining(offer.expiresAt)
    }

    /**
     * Replaces the demo polyline with a Valhalla-routed one. Suspends on the
     * caller's scope (screens use LaunchedEffect); never clears the map on
     * failure and never throws. A cancellation also flags the fallback so the
     * next screen can retry instead of staying stuck in Loading.
     */
    suspend fun refreshRoute() {
        if (routeRequestInFlight) return
        routeRequestInFlight = true
        routeState = ToiRouteState.Loading
        try {
            val result = routingClient.route(
                pickup = ToiDemoData.pickup,
                dropoff = ToiDemoData.dropoff,
                token = toiActiveRoutingToken(role, routingSession),
            )
            val resolution = resolveToiRoute(
                fallbackRoute = route,
                fallbackDistanceKm = routeDistanceKm,
                fallbackDurationSeconds = routeDurationSeconds,
                result = result,
            )
            route = resolution.points
            routeDistanceKm = resolution.distanceKm
            routeDurationSeconds = resolution.durationSeconds
            routeState = resolution.state
            routeSource = resolution.source
            if (resolution.state == ToiRouteState.Ready) {
                distanceKm = resolution.distanceKm
            }
        } finally {
            routeRequestInFlight = false
            if (routeState == ToiRouteState.Loading) {
                routeState = ToiRouteState.Fallback
            }
        }
    }

    /**
     * Fetches the advisory quote once per screen entry/tier change. Failures,
     * timeouts and malformed payloads leave [quotePreview] null and flag
     * [ToiQuoteState.Fallback], so the existing local fare renders unchanged.
     * The quote is never sent back with CreateRide.
     */
    suspend fun refreshQuote() {
        if (!isBackend) return
        val client = backend ?: return
        if (quoteRequestInFlight) return
        val serviceIndex = selectedServiceIndex
        quoteRequestInFlight = true
        quoteState = ToiQuoteState.Loading
        quotePreview = null
        try {
            val result = client.getQuote(
                pickup = ToiDemoData.pickup,
                dropoff = ToiDemoData.dropoff,
                serviceTier = toiQuoteServiceTier(serviceIndex),
                paymentMethod = toiQuotePaymentMethod(paymentMethod),
            )
            if (selectedServiceIndex != serviceIndex) return
            val preview = result.getOrNull()?.let(::toiQuotePreview)
            quotePreview = preview
            quoteState = if (preview != null) ToiQuoteState.Ready else ToiQuoteState.Fallback
        } finally {
            quoteRequestInFlight = false
            if (quoteState == ToiQuoteState.Loading) {
                quoteState = ToiQuoteState.Fallback
            }
        }
    }

    /**
     * Loads the anonymous nearby advisory once per pickup location. Auth and
     * dependency failures (401/403/503) hide it for the rest of the session so
     * the screen never retries in a loop.
     */
    suspend fun refreshNearbyDrivers() {
        if (!isBackend || nearbySuppressed) return
        val client = backend ?: return
        if (nearbyRequestInFlight) return
        val key = "${ToiDemoData.pickup.latitude},${ToiDemoData.pickup.longitude}"
        if (nearbyLastKey == key) return
        nearbyRequestInFlight = true
        try {
            val result = client.getNearbyDrivers(ToiDemoData.pickup)
            val error = result.exceptionOrNull()
            if (error is ToiBackendException && error.statusCode in NEARBY_HIDDEN_STATUSES) {
                nearbySuppressed = true
                nearbyAdvisory = null
                return
            }
            val response = result.getOrNull()
            if (response == null) {
                nearbyAdvisory = null
                return
            }
            nearbyLastKey = key
            nearbyAdvisory = toiNearbyAdvisoryLabel(response)
        } finally {
            nearbyRequestInFlight = false
        }
    }

    fun navigate(target: ToiDemoScreen) {
        screen = target
        if (isBackend && target in POLLED_SCREENS) ensureBackendPolling()
        if (isBackend && target == ToiDemoScreen.ActiveTrip) ensurePickupPin()
    }

    fun back() {
        when (screen) {
            ToiDemoScreen.RiderHome -> Unit
            ToiDemoScreen.DestinationSearch,
            ToiDemoScreen.ActiveTrip,
            ToiDemoScreen.TripComplete,
            ToiDemoScreen.TripHistory,
            ToiDemoScreen.Promotions,
            ToiDemoScreen.Account,
            -> screen = ToiDemoScreen.RiderHome
            ToiDemoScreen.BookingConfirm -> screen = ToiDemoScreen.DestinationSearch
            ToiDemoScreen.Matching -> screen = ToiDemoScreen.BookingConfirm
            ToiDemoScreen.DriverHome -> screen = ToiDemoScreen.RiderHome
            ToiDemoScreen.DriverOffer -> screen = ToiDemoScreen.DriverHome
            ToiDemoScreen.DriverPickup -> screen = ToiDemoScreen.DriverHome
            ToiDemoScreen.DriverComplete -> screen = ToiDemoScreen.DriverHome
            ToiDemoScreen.DriverTrips,
            ToiDemoScreen.DriverIncome,
            ToiDemoScreen.DriverAccount,
            -> screen = ToiDemoScreen.DriverHome
            ToiDemoScreen.DriverInTrip -> showNotice("Chuyến đang chạy — hoàn thành chuyến trước khi quay lại.")
        }
        role = if (screen.name.startsWith("Driver")) ToiRole.Driver else ToiRole.Rider
        if (isBackend && screen in POLLED_SCREENS) ensureBackendPolling()
    }

    fun selectService(index: Int) {
        selectedServiceIndex = index.coerceIn(0, ToiDemoCatalog.services.lastIndex)
    }

    fun setPayment(method: String) {
        paymentMethod = method
    }

    fun chooseDestination(place: ToiPlace) {
        dropoffLabel = if (place.subtitle.isBlank()) {
            place.title
        } else {
            "${place.title}, ${place.subtitle}"
        }
        distanceKm = place.distanceKm
        screen = ToiDemoScreen.BookingConfirm
    }

    fun confirmBooking() {
        if (!isBackend) {
            tripStage = ToiTripStage.Searching
            screen = ToiDemoScreen.Matching
            return
        }

        backendGeneration += 1
        cancelAfterBookingGeneration = null
        bookingIdempotencyKey = UUID.randomUUID().toString()
        backendTrip = null
        backendTripId = null
        backendOffer = null
        backendStage = null
        backendError = null
        backendStatus = "Đang tạo chuyến…"
        pickupPin = null
        pinExpiresAt = null
        pinVerified = false
        pinChallengeId = null
        tripStage = ToiTripStage.Searching
        screen = ToiDemoScreen.Matching
        role = ToiRole.Rider
        stopBackendPolling()
        launchBookingCreate()
    }

    fun assignDriver() {
        if (tripStage != ToiTripStage.Searching) return
        tripStage = ToiTripStage.DriverAssigned
        screen = ToiDemoScreen.ActiveTrip
        role = ToiRole.Rider
    }

    fun cancelTrip() {
        if (!isBackend) {
            if (tripStage != ToiTripStage.Idle) {
                addHistory(completed = false)
            }
            tripStage = ToiTripStage.Idle
            screen = ToiDemoScreen.RiderHome
            role = ToiRole.Rider
            showNotice("Đã huỷ chuyến.")
            return
        }

        val client = backend ?: return
        val previousGeneration = backendGeneration
        val generation = ++backendGeneration
        stopBackendPolling()
        pinJob?.cancel()
        pinJob = null
        val snapshot = backendTrip
        val tripId = backendTripId ?: snapshot?.tripId

        if (tripId == null) {
            if (cancelAfterBookingGeneration == null) {
                cancelAfterBookingGeneration = previousGeneration
            }
            resetRiderAfterCancel()
            showNotice("Đã huỷ tìm chuyến.")
            return
        }

        backendStatus = "Đang huỷ chuyến…"
        workScope().launch {
            val version = snapshot?.statusVersion
            val result = if (version != null) {
                client.cancel(tripId, version)
            } else {
                val latest = client.getTrip(tripId).getOrNull()
                if (latest == null) {
                    Result.failure(IllegalStateException("Không đọc được trạng thái chuyến."))
                } else {
                    client.cancel(tripId, latest.statusVersion)
                }
            }
            if (generation != backendGeneration) return@launch

            val cancelled = result.getOrNull()
            if (cancelled != null) {
                backendTrip = cancelled
                backendStage = cancelled.state
                backendError = null
                pickupPin = null
                pinExpiresAt = null
                pinVerified = false
                pinChallengeId = null
                backendOffer = null
                tripStage = ToiTripStage.Idle
                resetRiderAfterCancel()
            } else {
                backendError = backendErrorMessage(result.exceptionOrNull())
                showNotice("Không huỷ được chuyến: $backendError")
            }
        }
    }

    fun endRiderTrip() {
        if (isBackend) {
            showNotice("Chuyến backend chỉ hoàn tất khi tài xế kết thúc.")
            return
        }
        tripStage = ToiTripStage.Completed
        lastPaymentMethod = paymentMethod
        addHistory()
        screen = ToiDemoScreen.TripComplete
    }

    fun acceptOffer() {
        if (!isBackend) {
            tripStage = ToiTripStage.DriverAssigned
            screen = ToiDemoScreen.DriverPickup
            role = ToiRole.Driver
            return
        }

        if (backendBusy) return
        val offer = backendOffer
        if (offer == null) {
            showNotice("Chưa có chuyến mới để nhận.")
            refreshBackendOffer()
            return
        }
        val client = backend ?: return
        val generation = backendGeneration
        backendBusy = true
        backendError = null
        backendStatus = "Đang nhận chuyến…"
        workScope().launch {
            try {
                val result = client.accept(offer.tripId, offer)
                if (generation != backendGeneration) return@launch
                val accepted = result.getOrNull()
                if (accepted == null) {
                    backendError = backendErrorMessage(result.exceptionOrNull())
                    backendStatus = "Không nhận được chuyến"
                    showNotice("Không nhận được chuyến: $backendError")
                    refreshBackendOffer()
                    return@launch
                }

                backendTrip = null
                backendTripId = offer.tripId
                backendStage = "DRIVER_ACCEPTED"
                backendStatus = "Đã nhận chuyến"
                backendOffer = null
                tripStage = ToiTripStage.DriverAssigned
                screen = ToiDemoScreen.DriverPickup
                role = ToiRole.Driver
                pinVerified = false
                pickupPin = null
                pinExpiresAt = null
                pinChallengeId = null
                ensureBackendPolling()
                refreshDriverSnapshotNow(client, generation)
            } finally {
                if (generation == backendGeneration) backendBusy = false
            }
        }
    }

    fun declineOffer() {
        screen = ToiDemoScreen.DriverHome
        if (isBackend) {
            backendOffer = null
            showNotice("Đã bỏ qua trên màn hình; ưu đãi sẽ tự hết hạn trên backend.")
        } else {
            showNotice("Đã bỏ qua chuyến mẫu.")
        }
    }

    fun arrivePickup() {
        if (tripStage == ToiTripStage.DriverAssigned) {
            tripStage = ToiTripStage.ArrivedPickup
        }
    }

    fun verifyPin(pin: String) {
        if (!isValidToiPickupPin(pin)) {
            showNotice("PIN phải gồm đúng 6 chữ số.")
            return
        }
        if (!isBackend) {
            pinVerified = true
            showNotice("Đã xác thực PIN (demo).")
            return
        }
        if (pinVerified || pinVerifying) return
        val client = backend ?: return
        val tripId = backendTripId ?: run {
            showNotice("Chưa có chuyến để xác thực.")
            return
        }
        val generation = backendGeneration
        pinVerifying = true
        backendError = null
        workScope().launch {
            try {
                var challengeId = backendTrip?.pickupChallengeId
                val refreshed = client.getDriverTrip(tripId).getOrNull()
                if (refreshed != null && generation == backendGeneration) {
                    applyBackendSnapshot(refreshed)
                    challengeId = refreshed.pickupChallengeId
                }
                if (challengeId.isNullOrBlank()) {
                    val message = "Chưa có mã PIN cho chuyến này."
                    backendError = message
                    showNotice(message)
                    return@launch
                }

                val result = client.verifyPin(tripId, challengeId, pin)
                if (generation != backendGeneration) return@launch
                if (result.getOrNull()?.verified == true) {
                    pinVerified = true
                    backendError = null
                    backendStatus = "PIN đã xác thực"
                    showNotice("Xác thực PIN thành công.")
                } else {
                    backendError = backendErrorMessage(result.exceptionOrNull())
                    showNotice("PIN chưa đúng: $backendError")
                }
            } finally {
                pinVerifying = false
            }
        }
    }

    fun startDriverTrip() {
        if (!isBackend) {
            if (tripStage == ToiTripStage.DriverAssigned || tripStage == ToiTripStage.ArrivedPickup) {
                tripStage = ToiTripStage.InTrip
                screen = ToiDemoScreen.DriverInTrip
            }
            return
        }

        val snapshot = backendTrip
        if (!pinVerified) {
            showNotice("Xác thực PIN điểm đón trước khi bắt đầu.")
            return
        }
        if (snapshot == null) {
            showNotice("Chưa có trạng thái chuyến từ backend.")
            refreshBackendOnce()
            return
        }
        if (snapshot.state != "READY_TO_START") {
            showNotice("Chuyến chưa sẵn sàng để bắt đầu (${snapshot.state}).")
            return
        }
        val reservationId = snapshot.reservationId
        if (reservationId.isNullOrBlank()) {
            showNotice("Thiếu reservationId của chuyến.")
            return
        }
        if (backendBusy) return
        val client = backend ?: return
        val generation = backendGeneration
        backendBusy = true
        backendError = null
        backendStatus = "Đang bắt đầu chuyến…"
        workScope().launch {
            try {
                val result = client.start(
                    tripId = snapshot.tripId,
                    reservationId = reservationId,
                    matchingRound = snapshot.matchingRound,
                    expectedVersion = snapshot.statusVersion,
                )
                if (generation != backendGeneration) return@launch
                val started = result.getOrNull()
                if (started == null) {
                    val failure = result.exceptionOrNull()
                    if (failure is ToiBackendException &&
                        failure.code == "PICKUP_VERIFICATION_REQUIRED"
                    ) {
                        pinVerified = false
                    }
                    backendError = backendErrorMessage(failure)
                    backendStatus = "Không bắt đầu được chuyến"
                    showNotice("Không bắt đầu được: $backendError")
                    refreshDriverSnapshotNow(client, generation)
                    return@launch
                }
                applyBackendSnapshot(started)
                if (screen != ToiDemoScreen.DriverComplete) {
                    screen = ToiDemoScreen.DriverInTrip
                    role = ToiRole.Driver
                }
                backendStatus = "Đang chở khách"
                ensureBackendPolling()
            } finally {
                if (generation == backendGeneration) backendBusy = false
            }
        }
    }

    fun completeDriverTrip() {
        if (!isBackend) {
            if (tripStage != ToiTripStage.InTrip) return
            tripStage = ToiTripStage.Completed
            lastPaymentMethod = paymentMethod
            addHistory(tip = lastTip, rating = lastRating)
            driverIncomeToday += fareAmount + lastTip
            driverTripsToday += 1
            screen = ToiDemoScreen.DriverComplete
            return
        }

        if (backendBusy) return
        val snapshot = backendTrip
        if (snapshot == null) {
            showNotice("Chưa có trạng thái chuyến từ backend.")
            refreshBackendOnce()
            return
        }
        if (snapshot.state != "IN_PROGRESS") {
            showNotice("Chuyến chưa ở trạng thái đang chạy (${snapshot.state}).")
            return
        }
        val reservationId = snapshot.reservationId
        if (reservationId.isNullOrBlank()) {
            showNotice("Thiếu reservationId của chuyến.")
            return
        }
        val client = backend ?: return
        val generation = backendGeneration
        backendBusy = true
        backendError = null
        backendStatus = "Đang hoàn thành chuyến…"
        workScope().launch {
            try {
                val result = client.complete(
                    tripId = snapshot.tripId,
                    reservationId = reservationId,
                    matchingRound = snapshot.matchingRound,
                    expectedVersion = snapshot.statusVersion,
                )
                if (generation != backendGeneration) return@launch
                val completed = result.getOrNull()
                if (completed == null) {
                    backendError = backendErrorMessage(result.exceptionOrNull())
                    backendStatus = "Không hoàn thành được chuyến"
                    showNotice("Không hoàn thành được: $backendError")
                    refreshDriverSnapshotNow(client, generation)
                    return@launch
                }
                role = ToiRole.Driver
                applyBackendSnapshot(completed)
                if (screen != ToiDemoScreen.DriverComplete) {
                    screen = ToiDemoScreen.DriverComplete
                }
                backendStatus = "Chuyến đã hoàn tất"
            } finally {
                if (generation == backendGeneration) backendBusy = false
            }
        }
    }

    fun openCurrentDriverTrip() {
        role = ToiRole.Driver
        if (isBackend) {
            when (tripStage) {
                ToiTripStage.InTrip -> screen = ToiDemoScreen.DriverInTrip
                ToiTripStage.DriverAssigned,
                ToiTripStage.ArrivedPickup,
                -> screen = ToiDemoScreen.DriverPickup
                else -> {
                    screen = ToiDemoScreen.DriverOffer
                    refreshBackendOffer()
                }
            }
            ensureBackendPolling()
            return
        }
        screen = when (tripStage) {
            ToiTripStage.Idle, ToiTripStage.Completed, ToiTripStage.Searching -> ToiDemoScreen.DriverOffer
            ToiTripStage.DriverAssigned, ToiTripStage.ArrivedPickup -> ToiDemoScreen.DriverPickup
            ToiTripStage.InTrip -> ToiDemoScreen.DriverInTrip
        }
    }

    fun toggleDriverOnline() {
        if (!isBackend) {
            driverOnline = !driverOnline
            showNotice(if (driverOnline) "Bạn đang trực tuyến." else "Bạn đã chuyển sang ngoại tuyến.")
            return
        }

        if (backendBusy) return
        val client = backend ?: return
        val goingOnline = !driverOnline
        backendBusy = true
        backendError = null
        backendStatus = if (goingOnline) "Đang bật trực tuyến…" else "Đang tắt trực tuyến…"
        workScope().launch {
            try {
                val result = if (goingOnline) client.goOnline() else client.goOffline()
                val state = result.getOrNull()
                if (state == null) {
                    backendError = backendErrorMessage(result.exceptionOrNull())
                    backendStatus = "Không đổi được trạng thái"
                    showNotice("Không đổi được trạng thái: $backendError")
                } else {
                    driverOnline = state.status == "AVAILABLE" ||
                        state.status == "RESERVED" ||
                        state.status == "ON_TRIP"
                    backendStatus = if (driverOnline) "Bạn đang trực tuyến" else "Bạn đã ngoại tuyến"
                    showNotice(if (driverOnline) "Bạn đang trực tuyến." else "Bạn đã chuyển sang ngoại tuyến.")
                }
            } finally {
                backendBusy = false
            }
        }
    }

    fun switchToDriver() {
        role = ToiRole.Driver
        screen = ToiDemoScreen.DriverHome
    }

    fun switchToRider() {
        role = ToiRole.Rider
        screen = ToiDemoScreen.RiderHome
    }

    /** Resets the current demo session; history is retained. */
    fun resetDemoSession() {
        selectedServiceIndex = 1
        paymentMethod = ToiDemoCatalog.paymentMethods.first()
        promoApplied = false
        pickupLabel = ToiDemoData.PICKUP_LABEL
        dropoffLabel = ToiDemoData.DROPOFF_LABEL
        distanceKm = 4.3
        route = ToiDemoData.route
        routeDistanceKm = distanceKm
        routeDurationSeconds = 0.0
        routeState = ToiRouteState.Idle
        routeSource = "demo"
        quoteState = ToiQuoteState.Idle
        quotePreview = null
        quoteRequestInFlight = false
        nearbyAdvisory = null
        nearbyRequestInFlight = false
        nearbySuppressed = false
        nearbyLastKey = null
        tripStage = ToiTripStage.Idle
        driverOnline = true
        lastTip = 0L
        lastRating = 0
        driverIncomeToday = 1_250_000L
        driverTripsToday = 12
        driverRating = 4.9
        driverRatingCount = 128
        pickupPin = null
        pinVerified = false
        role = ToiRole.Rider
        screen = ToiDemoScreen.RiderHome
        showNotice("Đã đặt lại phiên demo.")
    }

    /** Center action on the rider bottom bar: start a new booking. */
    fun riderPrimaryAction() {
        role = ToiRole.Rider
        screen = ToiDemoScreen.DestinationSearch
    }

    /** Center action on the driver bottom bar: continue the trip or find a passenger. */
    fun driverPrimaryAction() {
        role = ToiRole.Driver
        if (isBackend) {
            when (tripStage) {
                ToiTripStage.InTrip -> screen = ToiDemoScreen.DriverInTrip
                ToiTripStage.DriverAssigned,
                ToiTripStage.ArrivedPickup,
                -> screen = ToiDemoScreen.DriverPickup
                else -> {
                    screen = ToiDemoScreen.DriverOffer
                    refreshBackendOffer()
                }
            }
            ensureBackendPolling()
            return
        }
        when (tripStage) {
            ToiTripStage.InTrip -> screen = ToiDemoScreen.DriverInTrip
            ToiTripStage.ArrivedPickup,
            ToiTripStage.DriverAssigned,
            -> screen = ToiDemoScreen.DriverPickup
            else -> {
                driverOnline = true
                screen = ToiDemoScreen.DriverOffer
            }
        }
    }

    fun applyPromo() {
        promoApplied = true
        showNotice("Đã áp dụng ưu đãi 20% cho chuyến này.")
    }

    /**
     * Persists the rider's rating and tip into the latest trip record and the
     * driver aggregate. Called when the rider confirms the completion screen.
     */
    fun submitTripFeedback(rating: Int, tip: Long) {
        val safeRating = rating.coerceIn(1, 5)
        val safeTip = tip.coerceAtLeast(0L)
        lastRating = safeRating
        lastTip = safeTip
        lastPaymentMethod = paymentMethod
        val latest = history.firstOrNull()
        if (latest != null) {
            history[0] = latest.copy(
                tip = safeTip,
                rating = safeRating,
                paymentMethod = paymentMethod,
                discount = if (promoApplied) {
                    (selectedService.baseFare - fareAmount).coerceAtLeast(0L)
                } else {
                    0L
                },
            )
        }
        val newCount = driverRatingCount + 1
        driverRating = ((driverRating * driverRatingCount) + safeRating) / newCount
        driverRatingCount = newCount
    }

    fun showNotice(message: String) {
        notice = message
    }

    fun clearNotice() {
        notice = null
    }

    fun seedTripStage(stage: ToiTripStage) {
        tripStage = stage
    }

    fun seedScreen(target: ToiDemoScreen) {
        screen = target
        role = if (target.name.startsWith("Driver")) ToiRole.Driver else ToiRole.Rider
    }

    // ---------------------------------------------------------------------
    // Backend polling / commands
    // ---------------------------------------------------------------------

    /** Starts the ~1.5 s poll loop for the current backend screen. */
    fun ensureBackendPolling() {
        if (!isBackend) return
        if (pollJob?.isActive == true) return
        val client = backend ?: return
        val generation = backendGeneration
        pollJob = workScope().launch {
            while (isActive && generation == backendGeneration) {
                when (screen) {
                    ToiDemoScreen.Matching,
                    ToiDemoScreen.ActiveTrip,
                    -> pollRiderOnce(client, generation)
                    ToiDemoScreen.DriverOffer -> pollOfferOnce(client, generation)
                    ToiDemoScreen.DriverPickup,
                    ToiDemoScreen.DriverInTrip,
                    -> pollDriverOnce(client, generation)
                    else -> break
                }
                delay(POLL_INTERVAL_MILLIS)
            }
        }
    }

    /** One-shot retry used by the Matching screen after a transport error. */
    fun retryBackend() {
        if (!isBackend) return
        backendError = null
        if (backendTripId == null) {
            backendStatus = "Đang tạo lại chuyến…"
            launchBookingCreate()
        } else {
            backendStatus = "Đang đồng bộ…"
            refreshBackendOnce()
            ensureBackendPolling()
        }
    }

    /** Aligns the DriverHome switch with the authoritative Driver state. */
    fun refreshDriverState() {
        if (!isBackend) return
        val client = backend ?: return
        workScope().launch {
            val state = client.getDriverState().getOrNull() ?: return@launch
            driverOnline = when (state.status) {
                "AVAILABLE", "RESERVED", "ON_TRIP" -> true
                "OFFLINE" -> false
                else -> driverOnline
            }
        }
    }

    /** Loads the current offer when the driver offer screen is entered. */
    fun refreshBackendOffer() {
        if (!isBackend) return
        val client = backend ?: return
        val generation = backendGeneration
        workScope().launch { pollOfferOnce(client, generation) }
    }

    /** Refreshes whichever backend resource the current screen owns. */
    fun refreshBackendOnce() {
        if (!isBackend) return
        val client = backend ?: return
        val generation = backendGeneration
        workScope().launch {
            when (screen) {
                ToiDemoScreen.DriverOffer -> pollOfferOnce(client, generation)
                ToiDemoScreen.DriverPickup,
                ToiDemoScreen.DriverInTrip,
                -> pollDriverOnce(client, generation)
                else -> pollRiderOnce(client, generation)
            }
        }
    }

    /**
     * One poll tick for the resource owned by the visible screen. Public and
     * suspend so a screen/test can drive it directly; failures stay in state.
     */
    suspend fun refreshBackendTrip() {
        if (!isBackend) return
        val client = backend ?: return
        val generation = backendGeneration
        when (screen) {
            ToiDemoScreen.DriverOffer -> pollOfferOnce(client, generation)
            ToiDemoScreen.DriverPickup,
            ToiDemoScreen.DriverInTrip,
            ToiDemoScreen.DriverHome,
            -> pollDriverOnce(client, generation)
            else -> pollRiderOnce(client, generation)
        }
    }

    private fun launchBookingCreate() {
        if (!isBackend) return
        val client = backend ?: return
        val generation = backendGeneration
        val key = bookingIdempotencyKey
        workScope().launch {
            val result = client.createRide(ToiDemoData.pickup, ToiDemoData.dropoff, key)
            val snapshot = result.getOrNull()
            if (snapshot != null) {
                // The Rider cancelled while CreateRide was still in flight:
                // undo the newly created Trip instead of leaving it active.
                if (cancelAfterBookingGeneration == generation) {
                    cancelAfterBookingGeneration = null
                    client.cancel(snapshot.tripId, snapshot.statusVersion)
                    return@launch
                }
                if (generation != backendGeneration) return@launch
                applyBackendSnapshot(snapshot)
                ensureBackendPolling()
                return@launch
            }

            if (cancelAfterBookingGeneration == generation) {
                cancelAfterBookingGeneration = null
                return@launch
            }
            if (generation != backendGeneration) return@launch
            val error = result.exceptionOrNull()
            if (error is ToiBackendException && error.code == "ACTIVE_TRIP_CONFLICT") {
                val active = client.getActiveRide().getOrNull()
                if (generation != backendGeneration) return@launch
                if (active != null) {
                    applyBackendSnapshot(active)
                    ensureBackendPolling()
                    showNotice("Đang tiếp tục chuyến hiện có.")
                    return@launch
                }
            }
            backendError = backendErrorMessage(error)
            backendStatus = "Không tạo được chuyến"
            showNotice("Backend: $backendError")
        }
    }

    private suspend fun pollRiderOnce(client: ToiBackendClient, generation: Int) {
        val tripId = backendTripId
        val result: Result<ToiBackendTrip?> =
            if (tripId != null) client.getTrip(tripId) else client.getActiveRide()
        if (generation != backendGeneration) return
        val snapshot = result.getOrNull()
        if (snapshot != null) {
            applyBackendSnapshot(snapshot)
            return
        }
        val error = result.exceptionOrNull()
        if (error == null) {
            // No active trip yet is a valid state, not a transport failure.
            backendError = null
            if (screen == ToiDemoScreen.Matching) {
                backendStatus = "Chưa có chuyến — đang chờ đặt xe"
            }
            return
        }
        if (error is ToiBackendException && error.code == "ACTIVE_TRIP_NOT_FOUND") return
        if (screen == ToiDemoScreen.Matching || screen == ToiDemoScreen.ActiveTrip) {
            markBackendPollFailure(error, "Mất kết nối — đang thử lại…")
        }
    }

    private suspend fun pollOfferOnce(client: ToiBackendClient, generation: Int) {
        val result = client.getOffer()
        if (generation != backendGeneration) return
        if (screen != ToiDemoScreen.DriverOffer) return
        val offer = result.getOrNull()
        val error = result.exceptionOrNull()
        if (error != null) {
            markBackendPollFailure(error, "Không tải được chuyến mới")
            return
        }
        backendError = null
        backendOffer = offer
        backendStatus = when {
            offer == null -> "Đang chờ chuyến mới…"
            offer.state == "EXPIRED" -> "Chuyến mời đã hết hạn"
            else -> "Có chuyến mới"
        }
    }

    private suspend fun pollDriverOnce(client: ToiBackendClient, generation: Int) {
        val tripId = backendTripId
        val result: Result<ToiBackendTrip?> =
            if (tripId != null) client.getDriverTrip(tripId) else client.getDriverActiveRide()
        if (generation != backendGeneration) return
        val snapshot = result.getOrNull()
        if (snapshot != null) {
            backendTripId = snapshot.tripId
            applyBackendSnapshot(snapshot)
            return
        }
        val error = result.exceptionOrNull()
        if (error == null) {
            // No assigned trip yet is a valid state, not a transport failure.
            backendError = null
            backendStatus = "Chưa có chuyến được gán"
            return
        }
        if (error is ToiBackendException && error.code == "ACTIVE_TRIP_NOT_FOUND") {
            backendError = null
            backendStatus = "Chưa có chuyến được gán"
            if (screen == ToiDemoScreen.DriverPickup || screen == ToiDemoScreen.DriverInTrip) {
                tripStage = ToiTripStage.Idle
                screen = ToiDemoScreen.DriverHome
                role = ToiRole.Driver
                stopBackendPolling()
                showNotice("Chuyến không còn hoạt động.")
            }
            return
        }
        markBackendPollFailure(error, "Mất kết nối — đang thử lại…")
    }

    private suspend fun refreshDriverSnapshotNow(client: ToiBackendClient, generation: Int) {
        val tripId = backendTripId ?: return
        val snapshot = client.getDriverTrip(tripId).getOrNull() ?: return
        if (generation != backendGeneration) return
        applyBackendSnapshot(snapshot)
    }

    private fun applyBackendSnapshot(snapshot: ToiBackendTrip) {
        val current = backendTrip
        if (current != null &&
            current.tripId == snapshot.tripId &&
            snapshot.statusVersion < current.statusVersion
        ) {
            return
        }
        val mapped = mapBackendTripStage(snapshot.state)
        backendTrip = snapshot
        backendTripId = snapshot.tripId
        backendStage = snapshot.state
        backendError = null
        if (!(tripStage == ToiTripStage.ArrivedPickup && mapped == ToiTripStage.DriverAssigned)) {
            tripStage = mapped
        }
        backendStatus = backendStatusFor(snapshot.state)

        // A PIN belongs to the current assignment/challenge only. Clear it as
        // soon as the ride is back in matching or the challenge id changes.
        if (snapshot.state == "MATCHING" || snapshot.state == "DRIVER_RESERVED") {
            pickupPin = null
            pinExpiresAt = null
            pinChallengeId = null
        }
        val challengeId = snapshot.pickupChallengeId
        if (!challengeId.isNullOrBlank() && challengeId != pinChallengeId) {
            pickupPin = null
            pinExpiresAt = null
            pinChallengeId = null
        }

        when (snapshot.state) {
            "COMPLETED" -> {
                stopBackendPolling()
                recordBackendCompletion(snapshot)
                pickupPin = null
                pinExpiresAt = null
                if (screen == ToiDemoScreen.Matching || screen == ToiDemoScreen.ActiveTrip) {
                    screen = ToiDemoScreen.TripComplete
                    role = ToiRole.Rider
                } else if (screen == ToiDemoScreen.DriverInTrip || screen == ToiDemoScreen.DriverPickup) {
                    screen = ToiDemoScreen.DriverComplete
                    role = ToiRole.Driver
                }
            }
            "CANCELLED", "MATCH_FAILED" -> {
                stopBackendPolling()
                pickupPin = null
                pinExpiresAt = null
                pinVerified = false
                backendOffer = null
                val inRiderFlow = screen == ToiDemoScreen.Matching || screen == ToiDemoScreen.ActiveTrip
                val inDriverFlow = screen == ToiDemoScreen.DriverOffer ||
                    screen == ToiDemoScreen.DriverPickup ||
                    screen == ToiDemoScreen.DriverInTrip
                if (inRiderFlow || inDriverFlow) {
                    screen = if (role == ToiRole.Driver) ToiDemoScreen.DriverHome else ToiDemoScreen.RiderHome
                    showNotice(
                        if (snapshot.state == "CANCELLED") "Chuyến đã được huỷ."
                        else "Không tìm được tài xế.",
                    )
                }
            }
            "IN_PROGRESS" -> {
                if (screen == ToiDemoScreen.DriverPickup) {
                    screen = ToiDemoScreen.DriverInTrip
                    role = ToiRole.Driver
                }
            }
        }

        if (snapshot.state in PIN_STATES) {
            ensurePickupPin()
        }
    }

    private fun ensurePickupPin() {
        if (role != ToiRole.Rider) return
        if (screen != ToiDemoScreen.Matching && screen != ToiDemoScreen.ActiveTrip) return
        val client = backend ?: return
        val tripId = backendTripId ?: return
        val state = backendTrip?.state ?: return
        if (state !in PIN_STATES) return
        if (pickupPin != null || pinJob?.isActive == true) return
        val generation = backendGeneration
        pinJob = workScope().launch {
            val challenge = client.getPickupChallenge(tripId).getOrNull()
            if (generation != backendGeneration) return@launch
            val currentChallengeId = backendTrip?.pickupChallengeId
            if (!currentChallengeId.isNullOrBlank() &&
                challenge?.challengeId != currentChallengeId
            ) {
                return@launch
            }
            if (challenge != null && isValidToiPickupPin(challenge.pin)) {
                pickupPin = challenge.pin
                pinExpiresAt = challenge.expiresAt
                pinChallengeId = challenge.challengeId
            }
        }
    }

    private fun stopBackendPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    private fun resetRiderAfterCancel() {
        tripStage = ToiTripStage.Idle
        screen = ToiDemoScreen.RiderHome
        role = ToiRole.Rider
        backendStatus = "Đã huỷ chuyến"
    }

    private fun recordBackendCompletion(snapshot: ToiBackendTrip) {
        if (completionRecordedTripId == snapshot.tripId) return
        completionRecordedTripId = snapshot.tripId
        addHistory()
        if (role == ToiRole.Driver) {
            driverIncomeToday += fareAmount
            driverTripsToday += 1
        }
    }

    private fun backendStatusFor(state: String?): String = when (state) {
        "MATCHING" -> "Đang tìm tài xế…"
        "DRIVER_RESERVED" -> "Đã gửi chuyến cho tài xế…"
        "DRIVER_ACCEPTED" -> "Tài xế đã nhận chuyến"
        "READY_TO_START" -> "Tài xế đã sẵn sàng đón"
        "IN_PROGRESS" -> "Chuyến đang di chuyển"
        "COMPLETED" -> "Chuyến đã hoàn tất"
        "CANCELLED" -> "Chuyến đã huỷ"
        "MATCH_FAILED" -> "Không tìm được tài xế"
        "RECOVERING" -> "Đang khôi phục chuyến…"
        else -> state ?: "Backend"
    }

    private fun markBackendPollFailure(error: Throwable?, status: String) {
        val hadError = backendError != null
        backendError = backendErrorMessage(error)
        backendStatus = status
        if (!hadError) showNotice("Backend: $backendError")
    }

    private fun backendErrorMessage(error: Throwable?): String = when (error) {
        null -> "Lỗi không xác định."
        is ToiBackendException -> when (error.code) {
            "UNAUTHENTICATED", "FORBIDDEN", "DRIVER_SESSION_INVALID" ->
                "Phiên backend không hợp lệ hoặc đã hết hạn."
            "ACTIVE_TRIP_CONFLICT" -> "Bạn đang có chuyến hoạt động."
            "PICKUP_PIN_INVALID" -> "PIN không đúng." +
                (error.remainingAttempts?.let { " Còn $it lần thử." } ?: "")
            "PICKUP_PIN_LOCKED" -> "PIN tạm khoá do sai quá nhiều lần."
            "PICKUP_CHALLENGE_EXPIRED", "PICKUP_CHALLENGE_REVOKED" ->
                "Mã PIN điểm đón đã hết hạn."
            "PICKUP_VERIFICATION_REQUIRED" -> "Cần xác thực PIN trước khi bắt đầu."
            "STALE_OFFER", "STALE_ASSIGNMENT", "STALE_VERSION", "START_CONFLICT",
            "COMPLETE_CONFLICT", "CANCEL_CONFLICT",
            -> "Chuyến đã thay đổi; đang làm mới trạng thái."
            else -> "Lỗi backend (${error.code})."
        }
        else -> "Không kết nối được backend."
    }

    private fun formatBackendPoint(point: ToiBackendGeo): String =
        String.format(Locale.US, "%.5f, %.5f", point.latitude, point.longitude)

    /** Demo service cards map to the commercial tier names accepted by /quotes. */
    private fun toiQuoteServiceTier(index: Int): String = when (index) {
        0 -> "MOTORBIKE"
        1 -> "CAR"
        2 -> "LARGE_CAR"
        else -> "CAR"
    }

    private fun toiQuotePaymentMethod(method: String): String = when (method) {
        "Thẻ ngân hàng" -> "CARD"
        "Ví TỚI" -> "WALLET"
        else -> "CASH"
    }

    private fun addHistory(
        completed: Boolean = true,
        tip: Long = 0L,
        rating: Int = 0,
    ) {
        history.add(
            0,
            ToiTripRecord(
                id = (history.maxOfOrNull { it.id } ?: 0L) + 1,
                pickup = pickupLabel,
                dropoff = dropoffLabel,
                fare = if (completed) fareAmount else selectedService.baseFare,
                serviceTitle = selectedService.title,
                driverName = if (isBackend) "Tài xế TỚI" else ToiDemoData.DRIVER_NAME,
                whenLabel = "Vừa xong",
                completed = completed,
                paymentMethod = paymentMethod,
                tip = tip,
                rating = rating,
                discount = if (completed && promoApplied) {
                    (selectedService.baseFare - fareAmount).coerceAtLeast(0L)
                } else {
                    0L
                },
            ),
        )
    }

    private companion object {
        const val POLL_INTERVAL_MILLIS = 1_500L
        val NEARBY_HIDDEN_STATUSES = setOf(401, 403, 503)
        val POLLED_SCREENS = setOf(
            ToiDemoScreen.Matching,
            ToiDemoScreen.ActiveTrip,
            ToiDemoScreen.DriverOffer,
            ToiDemoScreen.DriverPickup,
            ToiDemoScreen.DriverInTrip,
        )
        val PIN_STATES = setOf("DRIVER_ACCEPTED", "READY_TO_START")
    }
}
