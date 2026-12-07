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
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendDailyEarnings
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendDriverDailyEarnings
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendEarningsSummary
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendException
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendFare
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendGeo
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendHistoryItem
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendHistoryPage
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendNearbyDrivers
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendOffer
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendQuote
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendReceipt
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTrip
import dev.ridehailing.mobile.presentation.toi.backend.isValidToiPickupPin
import dev.ridehailing.mobile.presentation.toi.backend.toiOfferSecondsRemaining
import dev.ridehailing.mobile.presentation.toi.geocode.CachingToiGeocoder
import dev.ridehailing.mobile.presentation.toi.geocode.NominatimToiGeocoder
import dev.ridehailing.mobile.presentation.toi.geocode.ToiGeocodePlace
import dev.ridehailing.mobile.presentation.toi.geocode.ToiGeocoder
import dev.ridehailing.mobile.presentation.toi.geocode.toiCompactPlaceLabel
import dev.ridehailing.mobile.presentation.toi.geocode.toiDistanceKm
import dev.ridehailing.mobile.presentation.toi.location.ToiDriverLocationReporter
import dev.ridehailing.mobile.presentation.toi.location.ToiLocationProvider
import dev.ridehailing.mobile.presentation.toi.location.toiDriverLocationReporterFor
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoute
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingClient
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingMode
import java.text.NumberFormat
import java.time.Instant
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
    About,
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

/** Where the current pickup point came from. */
enum class ToiPickupSource { Demo, Gps }

/** Nominatim search lifecycle on the rider destination screen. */
enum class ToiDestinationSearchState { Idle, Loading, Results, Empty, Error }

/**
 * Pure TripState -> demo stage mapping. MATCHING and DRIVER_RESERVED are still
 * pre-accept, so the rider keeps seeing the searching state.
 *
 * Arrival is the server's `arrivedAt` fact, never the state name: the payment
 * saga can authorize a Trip straight from DRIVER_ACCEPTED to READY_TO_START
 * without the driver having reached the pickup point. Mapping READY_TO_START
 * to [ToiTripStage.ArrivedPickup] unconditionally told the rider the driver was
 * already there. DRIVER_ARRIVED is the one state whose name *is* that fact.
 */
internal fun mapBackendTripStage(state: String?, arrivedAt: String?): ToiTripStage =
    when (state?.trim()?.uppercase(Locale.US)) {
        "MATCHING", "DRIVER_RESERVED" -> ToiTripStage.Searching
        "DRIVER_ACCEPTED" -> ToiTripStage.DriverAssigned
        "READY_TO_START" ->
            if (arrivedAt.isNullOrBlank()) ToiTripStage.DriverAssigned
            else ToiTripStage.ArrivedPickup
        "DRIVER_ARRIVED" -> ToiTripStage.ArrivedPickup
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

/** Terminal receipt load; `Fallback` keeps the snapshot fare on screen. */
enum class ToiReceiptState { Idle, Loading, Ready, Fallback }

/** Rider history load; `Fallback` keeps the bundled local records. */
enum class ToiHistoryState { Idle, Loading, Ready, Fallback }

/** Driver earnings load; `Fallback` keeps the synthetic demo numbers. */
enum class ToiEarningsState { Idle, Loading, Ready, Fallback }

/** Authoritative backend fare label; non-VND currencies render verbatim. */
internal fun toiBackendFareLabel(fare: ToiBackendFare): String =
    if (fare.currency.equals("VND", ignoreCase = true)) {
        formatVnd(fare.amountMinor)
    } else {
        "${fare.amountMinor} ${fare.currency}"
    }

/** Validated quote fields safe to render; never a reservation or price lock. */
data class ToiQuotePreview(
    val amountMinor: Long,
    val currency: String,
    val distanceKm: Double,
    val etaMinutes: Int,
    val priceVersion: String? = null,
    val promoCode: String? = null,
    val promoDiscountMinor: Long = 0L,
)

/** Rejects a malformed quote so the screen keeps its local estimate. */
internal fun toiQuotePreview(quote: ToiBackendQuote): ToiQuotePreview? {
    if (quote.fare.amountMinor <= 0L) return null
    if (quote.fare.currency.isBlank()) return null
    if (!quote.distanceKm.isFinite() || quote.distanceKm < 0.0) return null
    if (quote.etaMinutes < 0) return null
    val pricingCode = quote.pricing?.promoCode?.trim()?.takeIf { it.isNotEmpty() }
    val quoteCode = quote.promoCode?.trim()?.takeIf { it.isNotEmpty() }
    return ToiQuotePreview(
        amountMinor = quote.fare.amountMinor,
        currency = quote.fare.currency,
        distanceKm = quote.distanceKm,
        etaMinutes = quote.etaMinutes,
        priceVersion = quote.fare.priceVersion,
        promoCode = pricingCode ?: quoteCode,
        promoDiscountMinor = quote.pricing?.promoDiscountMinor?.coerceAtLeast(0L) ?: 0L,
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
    /** Real WGS84 point used by CreateRide; null only for unsupported legacy rows. */
    val point: GeoPoint? = null,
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

/** Maps a commercial service tier onto the demo's existing service cards. */
internal fun toiServiceTitleForTier(tier: String?): String =
    when (tier?.trim()?.uppercase(Locale.US)) {
        "MOTORBIKE" -> "Xe máy"
        "CAR" -> "Ô tô"
        "LARGE_CAR" -> "Xe lớn"
        else -> "Xe máy"
    }

/** Maps a commercial payment method onto the demo's Vietnamese labels. */
internal fun toiPaymentLabelForMethod(method: String?): String =
    when (method?.trim()?.uppercase(Locale.US)) {
        "CARD" -> "Thẻ ngân hàng"
        "WALLET" -> "Ví TỚI"
        else -> "Tiền mặt"
    }

internal fun toiBackendPointLabel(point: ToiBackendGeo): String =
    String.format(Locale.US, "%.5f, %.5f", point.latitude, point.longitude)

/** Compact backend timestamp label for history rows; never throws. */
internal fun toiHistoryWhenLabel(raw: String?): String {
    if (raw.isNullOrBlank()) return "Gần đây"
    val local = runCatching { Instant.parse(raw) }
        .getOrNull()
        ?.atZone(java.time.ZoneId.systemDefault())
        ?: return raw.take(10)
    return String.format(
        Locale.US,
        "%02d/%02d · %02d:%02d",
        local.dayOfMonth,
        local.monthValue,
        local.hour,
        local.minute,
    )
}

/** Maps one history row into the existing local record shape. */
internal fun toiHistoryRecord(item: ToiBackendHistoryItem, localId: Long): ToiTripRecord =
    ToiTripRecord(
        id = localId,
        pickup = item.pickup?.let(::toiBackendPointLabel) ?: "Điểm đón",
        dropoff = item.dropoff?.let(::toiBackendPointLabel) ?: "Điểm đến",
        fare = item.fare?.amountMinor ?: 0L,
        serviceTitle = toiServiceTitleForTier(item.serviceTier),
        driverName = "Tài xế TỚI",
        whenLabel = toiHistoryWhenLabel(item.createdAt),
        completed = item.state.equals("COMPLETED", ignoreCase = true),
        paymentMethod = toiPaymentLabelForMethod(item.paymentMethod),
    )

/**
 * Normalizes backend daily earnings into at most [buckets] chart bars, newest
 * last. Zero totals stay flat instead of inventing activity.
 */
internal fun toiEarningsBars(
    days: List<ToiBackendDailyEarnings>,
    buckets: Int = 7,
): List<Pair<String, Float>> {
    if (days.isEmpty() || buckets <= 0) return emptyList()
    val chronological = days.take(buckets).reversed()
    val max = chronological.maxOf { it.totalMinor.coerceAtLeast(0L) }
    return chronological.map { day ->
        val label = day.date?.takeLast(2) ?: "—"
        val fraction = if (max <= 0L) 0f else day.totalMinor.coerceAtLeast(0L).toFloat() / max
        label to fraction
    }
}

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
        ToiPlace(
            "Văn phòng",
            "123 Phố Huế, Quận Hai Bà Trưng",
            3.2,
            GeoPoint(latitude = 21.0167, longitude = 105.8528),
        ),
        ToiPlace(
            "Nhà",
            "Tây Hồ, Quận Tây Hồ",
            6.8,
            GeoPoint(latitude = 21.0684, longitude = 105.8236),
        ),
    )

    val recentPlaces = listOf(
        ToiPlace(
            "Lotte Center Hà Nội",
            "Ba Đình",
            4.3,
            GeoPoint(latitude = 21.0313, longitude = 105.8128),
        ),
        ToiPlace(
            "Hồ Hoàn Kiếm",
            "Hoàn Kiếm",
            0.9,
            GeoPoint(latitude = 21.0285, longitude = 105.8538),
        ),
        ToiPlace(
            "Sân bay Nội Bài",
            "Sóc Sơn",
            24.5,
            GeoPoint(latitude = 21.2187, longitude = 105.8042),
        ),
        ToiPlace(
            "Nhà hát Lớn Hà Nội",
            "Hoàn Kiếm",
            1.6,
            GeoPoint(latitude = 21.0245, longitude = 105.8573),
        ),
        ToiPlace(
            "Phố cổ Hà Nội",
            "Hoàn Kiếm",
            0.8,
            GeoPoint(latitude = 21.0340, longitude = 105.8500),
        ),
        ToiPlace(
            "Hồ Tây",
            "Tây Hồ",
            6.8,
            GeoPoint(latitude = 21.0550, longitude = 105.8230),
        ),
    )

    val nearbySuggestions = listOf(
        ToiPlace(
            "Lotte Center Hà Nội",
            "Ba Đình · 4,3 km",
            4.3,
            GeoPoint(latitude = 21.0313, longitude = 105.8128),
        ),
        ToiPlace(
            "Hồ Hoàn Kiếm",
            "Hoàn Kiếm · 0,9 km",
            0.9,
            GeoPoint(latitude = 21.0285, longitude = 105.8538),
        ),
        ToiPlace(
            "Sân bay Nội Bài",
            "Sóc Sơn · 24,5 km",
            24.5,
            GeoPoint(latitude = 21.2187, longitude = 105.8042),
        ),
        ToiPlace(
            "Nhà hát Lớn Hà Nội",
            "Hoàn Kiếm · 1,6 km",
            1.6,
            GeoPoint(latitude = 21.0245, longitude = 105.8573),
        ),
        ToiPlace(
            "Phố cổ Hà Nội",
            "Hoàn Kiếm · 0,8 km",
            0.8,
            GeoPoint(latitude = 21.0340, longitude = 105.8500),
        ),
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
    geocoder: ToiGeocoder = CachingToiGeocoder(NominatimToiGeocoder()),
    locationReporter: ToiDriverLocationReporter? = null,
) {
    private val geocoding: ToiGeocoder = geocoder

    private val routingSession: ToiBackendSession? = backendSession
        ?.takeIf { it.isConfigured }

    private val backend: ToiBackendClient? = when {
        routingSession == null -> null
        backendClient != null -> backendClient
        else -> ToiBackendClient(routingSession)
    }

    private val driverLocationReporter: ToiDriverLocationReporter? =
        locationReporter ?: toiDriverLocationReporterFor(routingSession) {
            backend?.nextTelemetrySequence() ?: 0L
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

    /** Last promo code sent to `/quotes`; null means "no code". */
    var appliedPromoCode by mutableStateOf<String?>(null)
        private set

    /** Inline server rejection for the last promo attempt, if any. */
    var promoError by mutableStateOf<String?>(null)
        private set

    /** Selected real pickup point; defaults to the labelled demo fallback. */
    var pickup by mutableStateOf(ToiDemoData.pickup)
        private set
    /** Selected real dropoff point; defaults to the labelled demo fallback. */
    var dropoff by mutableStateOf(ToiDemoData.dropoff)
        private set
    var pickupSource by mutableStateOf(ToiPickupSource.Demo)
        private set
    var pickupLocating by mutableStateOf(false)
        private set
    /** Runtime permission is asked once per demo session, not on every entry. */
    var pickupPermissionRequested by mutableStateOf(false)
        private set

    /** True whenever the visible pickup is still the demo fallback. */
    val isPickupDemo: Boolean
        get() = pickupSource == ToiPickupSource.Demo

    /** Nominatim destination search state; saved places remain the fallback. */
    var destinationSearchState by mutableStateOf(ToiDestinationSearchState.Idle)
        private set
    var destinationSearchResults by mutableStateOf<List<ToiGeocodePlace>>(emptyList())
        private set
    private var destinationSearchGeneration = 0

    /** Driver telemetry is demo/bootstrap until a real fix is uploaded. */
    var driverLocationIsDemo by mutableStateOf(true)
        private set
    var driverLocationPermissionRequested by mutableStateOf(false)
        private set
    /** Last uploaded real driver fix; null keeps the bootstrap demo point. */
    var driverMapPoint by mutableStateOf<GeoPoint?>(null)
        private set
    private var driverLocationJob: Job? = null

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
    private var quoteRequestGeneration = 0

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

    /** Authoritative frozen fare from the latest Trip snapshot/receipt. */
    var backendFare by mutableStateOf<ToiBackendFare?>(null)
        private set

    /** Terminal receipt projection for the completed ride, if loaded. */
    var backendReceipt by mutableStateOf<ToiBackendReceipt?>(null)
        private set
    var receiptState by mutableStateOf(ToiReceiptState.Idle)
        private set

    /** Trip that already accepted a rating; one rating per backend trip. */
    var ratedTripId by mutableStateOf<String?>(null)
        private set
    var ratingBusy by mutableStateOf(false)
        private set

    /** Rider history projection; local records remain the fallback. */
    var historyState by mutableStateOf(ToiHistoryState.Idle)
        private set
    var historyNextCursor by mutableStateOf<String?>(null)
        private set

    /** Driver earnings projection; synthetic numbers remain the fallback. */
    var earningsState by mutableStateOf(ToiEarningsState.Idle)
        private set
    var earningsDays by mutableIntStateOf(1)
        private set
    var earningsSummary by mutableStateOf<ToiBackendEarningsSummary?>(null)
        private set
    var earningsDaily by mutableStateOf<ToiBackendDriverDailyEarnings?>(null)
        private set

    /** Server aggregate over Trip-owned ratings. */
    var backendRatingSummaryCount by mutableIntStateOf(0)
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
    private var dismissedOfferTripId: String? = null
    private var offerSnapshotTripId: String? = null
    private var historyRequestInFlight = false
    private var earningsRequestInFlight = false
    private var receiptRequestInFlight = false
    private var ratingRequestInFlight = false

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

    /** Local synthetic fare; only used before the backend freezes a fare. */
    private val localFareAmount: Long
        get() {
            val base = selectedService.baseFare
            return if (promoApplied) (base * 0.8).toLong() else base
        }

    /**
     * Authoritative backend fare once a Trip snapshot or receipt exists.
     * Falls back to the local demo fare so every screen keeps rendering.
     */
    val fareAmount: Long
        get() = backendFare?.amountMinor ?: localFareAmount

    val fareLabel: String
        get() = backendFare?.let(::toiBackendFareLabel) ?: formatVnd(localFareAmount)

    /** Receipt total (fare + tip); null until a terminal receipt is loaded. */
    val receiptTotalAmount: Long?
        get() = backendReceipt?.fare?.totalMinor
    val receiptTotalLabel: String?
        get() = backendReceipt?.let {
            toiBackendFareLabel(
                ToiBackendFare(
                    amountMinor = it.fare.totalMinor,
                    currency = it.fare.currency,
                ),
            )
        }
    val receiptDistanceKm: Double?
        get() = backendReceipt?.distanceKm
    val receiptPaymentLabel: String?
        get() = backendReceipt?.paymentMethod?.let(::toiPaymentLabelForMethod)
    val receiptServiceTitle: String?
        get() = backendReceipt?.serviceTier?.let(::toiServiceTitleForTier)

    /** Receipts are terminal-only; never render one for an active ride. */
    val canShowReceipt: Boolean
        get() = backendReceipt != null &&
            (!isBackend || backendTrip?.state in TERMINAL_TRIP_STATES)

    /** Rating is offered once, only on a terminal backend trip. */
    val canRateTrip: Boolean
        get() = !isBackend || backendTrip?.state == "COMPLETED"
    val isCurrentTripRated: Boolean
        get() = ratedTripId != null && ratedTripId == backendTripId

    /** Advisory quote labels; all null until a valid backend quote arrives. */
    val quoteFareLabel: String?
        get() = quotePreview?.let(::toiQuoteFareLabel)
    val quoteDistanceLabel: String?
        get() = quotePreview?.let(::toiQuoteDistanceLabel)
    val quoteEtaLabel: String?
        get() = quotePreview?.let(::toiQuoteEtaLabel)

    /** Server-priced discount line; null when no promo survived pricing. */
    val promoDiscountLabel: String?
        get() {
            val preview = quotePreview ?: return null
            if (appliedPromoCode == null) return null
            val code = preview.promoCode ?: appliedPromoCode ?: return null
            if (preview.promoDiscountMinor <= 0L) return null
            return "Giảm giá ($code): -${formatVnd(preview.promoDiscountMinor)}"
        }

    /**
     * Assigned pickup from the backend snapshot, mapped to a human place.
     * Local demo labels remain the fallback only when no snapshot was loaded;
     * unknown backend points never render raw coordinates.
     */
    val driverPickupLabel: String
        get() = backendTrip?.pickup?.let {
            ToiPlaceLabels.pickupLabel(it.latitude, it.longitude)
        } ?: pickupLabel

    /** Assigned dropoff from the backend snapshot, mapped like the pickup. */
    val driverDropoffLabel: String
        get() = backendTrip?.dropoff?.let {
            ToiPlaceLabels.dropoffLabel(it.latitude, it.longitude)
        } ?: dropoffLabel

    /** Authoritative service tier/payment from the offer snapshot. */
    val driverServiceTitle: String
        get() = backendTrip?.serviceTier?.let(::toiServiceTitleForTier)
            ?: selectedService.title
    val driverPaymentLabel: String
        get() = backendTrip?.paymentMethod?.let(::toiPaymentLabelForMethod)
            ?: paymentMethod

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
            val routePickup = backendTrip?.pickup?.toGeoPoint() ?: pickup
            val routeDropoff = backendTrip?.dropoff?.toGeoPoint() ?: dropoff
            val routeMatchesPoints = route.firstOrNull() == routePickup &&
                route.lastOrNull() == routeDropoff
            val result = routingClient.route(
                pickup = routePickup,
                dropoff = routeDropoff,
                token = toiActiveRoutingToken(role, routingSession),
            )
            val resolution = resolveToiRoute(
                fallbackRoute = if (routeMatchesPoints) {
                    route
                } else {
                    listOf(routePickup, routeDropoff)
                },
                fallbackDistanceKm = if (routeMatchesPoints) {
                    routeDistanceKm
                } else {
                    toiDistanceKm(routePickup, routeDropoff)
                },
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
     * Fetches the advisory quote once per screen entry/tier change. A promo
     * code is trimmed and uppercased before it reaches `/quotes`; a rejected
     * code keeps the previous quote and surfaces the server message inline.
     * Screen-entry/service changes pass `preservePreview = false`; a promo
     * re-quote keeps the old quote so an invalid code never blanks the fare.
     */
    suspend fun refreshQuote(
        promoCode: String? = appliedPromoCode,
        preservePreview: Boolean = false,
    ) {
        if (!isBackend) return
        val client = backend ?: return
        val serviceIndex = selectedServiceIndex
        val normalizedPromo = promoCode
            ?.trim()
            ?.uppercase(Locale.US)
            ?.takeIf { it.isNotEmpty() }
        val generation = ++quoteRequestGeneration
        quoteState = ToiQuoteState.Loading
        if (!preservePreview) quotePreview = null
        if (normalizedPromo == null) promoError = null
        try {
            val result = client.getQuote(
                pickup = pickup,
                dropoff = dropoff,
                serviceTier = toiQuoteServiceTier(serviceIndex),
                paymentMethod = toiQuotePaymentMethod(paymentMethod),
                promoCode = normalizedPromo,
            )
            if (generation != quoteRequestGeneration || selectedServiceIndex != serviceIndex) return
            val preview = result.getOrNull()?.let(::toiQuotePreview)
            if (preview != null) {
                quotePreview = preview
                quoteState = ToiQuoteState.Ready
                promoError = null
            } else {
                val error = result.exceptionOrNull() as? ToiBackendException
                quoteState = if (quotePreview != null) {
                    ToiQuoteState.Ready
                } else {
                    ToiQuoteState.Fallback
                }
                if (normalizedPromo != null) {
                    promoError = when (error?.code) {
                        "PROMO_INVALID" ->
                            "Mã khuyến mãi không hợp lệ (PROMO_INVALID). Kiểm tra lại hoặc xóa mã."
                        else -> error?.message ?: "Không áp dụng được mã ưu đãi."
                    }
                }
            }
        } finally {
            if (generation == quoteRequestGeneration && quoteState == ToiQuoteState.Loading) {
                quoteState = if (quotePreview != null) {
                    ToiQuoteState.Ready
                } else {
                    ToiQuoteState.Fallback
                }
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
        val key = "${pickup.latitude},${pickup.longitude}"
        if (nearbyLastKey == key) return
        nearbyRequestInFlight = true
        try {
            val result = client.getNearbyDrivers(pickup)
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

    /**
     * Loads the terminal receipt and adopts its frozen fare. Active rides never
     * request a receipt; a failure leaves the snapshot fare on screen.
     */
    suspend fun refreshReceipt() {
        if (!isBackend) return
        val client = backend ?: return
        val tripId = backendTripId ?: return
        val state = backendTrip?.state ?: return
        if (state !in TERMINAL_TRIP_STATES) return
        if (receiptRequestInFlight) return
        val generation = backendGeneration
        receiptRequestInFlight = true
        receiptState = ToiReceiptState.Loading
        try {
            val receipt = client.getReceipt(tripId).getOrNull()
            if (generation != backendGeneration) return
            if (receipt == null) {
                receiptState = ToiReceiptState.Fallback
                return
            }
            backendReceipt = receipt
            receiptState = ToiReceiptState.Ready
            backendFare = ToiBackendFare(
                amountMinor = receipt.fare.fareMinor,
                currency = receipt.fare.currency,
            )
            receipt.paymentMethod?.let { lastPaymentMethod = toiPaymentLabelForMethod(it) }
            receipt.rating?.let { rating ->
                ratedTripId = receipt.tripId
                lastRating = rating.stars.coerceIn(0, 5)
                lastTip = rating.tipMinor.coerceAtLeast(0L)
            }
        } finally {
            receiptRequestInFlight = false
            if (receiptState == ToiReceiptState.Loading) {
                receiptState = ToiReceiptState.Fallback
            }
        }
    }

    /**
     * Replaces the local history with the Rider-scoped backend page. A failure
     * keeps the bundled records so the screen is never empty.
     */
    suspend fun refreshHistory(limit: Int = 20) {
        if (!isBackend) return
        val client = backend ?: return
        if (historyRequestInFlight) return
        val generation = backendGeneration
        historyRequestInFlight = true
        historyState = ToiHistoryState.Loading
        try {
            val page = client.getHistory(limit).getOrNull()
            if (generation != backendGeneration) return
            if (page == null) {
                historyState = ToiHistoryState.Fallback
                return
            }
            val records = page.items.mapIndexed { index, item ->
                toiHistoryRecord(item, HISTORY_ID_BASE + index)
            }
            history.clear()
            history.addAll(records)
            historyNextCursor = page.nextCursor
            historyState = ToiHistoryState.Ready
        } finally {
            historyRequestInFlight = false
            if (historyState == ToiHistoryState.Loading) {
                historyState = ToiHistoryState.Fallback
            }
        }
    }

    /**
     * Loads the Trip-owned earnings projection for the requested window. Only
     * the 1-day window updates the DriverHome "today" metrics; any failure
     * keeps the previous values.
     */
    suspend fun refreshDriverEarnings(days: Int = earningsDays) {
        if (!isBackend) return
        val client = backend ?: return
        if (earningsRequestInFlight) return
        val window = days.coerceIn(1, MAX_EARNINGS_DAYS)
        val generation = backendGeneration
        earningsRequestInFlight = true
        earningsState = ToiEarningsState.Loading
        try {
            val summary = client.getEarningsSummary(window).getOrNull()
            val daily = client.getEarningsDaily(window).getOrNull()
            if (generation != backendGeneration) return
            if (summary == null && daily == null) {
                earningsState = ToiEarningsState.Fallback
                return
            }
            earningsDays = window
            if (summary != null) earningsSummary = summary
            if (daily != null) earningsDaily = daily
            earningsState = ToiEarningsState.Ready
            if (window == 1) {
                val today = daily?.days?.firstOrNull()
                when {
                    summary != null -> {
                        driverIncomeToday = summary.totalMinor
                        driverTripsToday = summary.completedTrips
                    }
                    today != null -> {
                        driverIncomeToday = today.totalMinor
                        driverTripsToday = today.trips
                    }
                }
            }
        } finally {
            earningsRequestInFlight = false
            if (earningsState == ToiEarningsState.Loading) {
                earningsState = ToiEarningsState.Fallback
            }
        }
    }

    /** Adopts the server rating aggregate when the Driver has any ratings. */
    suspend fun refreshDriverRatingSummary() {
        if (!isBackend) return
        val client = backend ?: return
        val summary = client.getDriverRatingSummary().getOrNull() ?: return
        if (summary.ratingCount <= 0) return
        backendRatingSummaryCount = summary.ratingCount
        driverRatingCount = summary.ratingCount
        driverRating = summary.averageStars.coerceIn(0.0, 5.0)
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
            ToiDemoScreen.About ->
                screen = if (role == ToiRole.Driver) {
                    ToiDemoScreen.DriverAccount
                } else {
                    ToiDemoScreen.Account
                }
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

    /**
     * Requests one device fix with an ~8 s bound, updates the pickup point and
     * reverse-geocodes a human label. Any failure keeps the current demo point
     * (never silently relabels it as GPS) and leaves the "Vị trí demo" badge.
     */
    suspend fun refreshPickupLocation(provider: ToiLocationProvider) {
        if (pickupLocating) return
        pickupLocating = true
        try {
            val fix = provider.currentLocation(ToiLocationProvider.DEFAULT_TIMEOUT_MILLIS)
                .getOrNull()
                ?.takeIf { it.isValid }
            if (fix == null) {
                if (pickupSource != ToiPickupSource.Gps) {
                    pickupSource = ToiPickupSource.Demo
                    showNotice("Không lấy được GPS — vẫn dùng vị trí demo.")
                } else {
                    showNotice("Không cập nhật được GPS — vẫn dùng vị trí gần nhất.")
                }
                return
            }
            pickup = GeoPoint(latitude = fix.latitude, longitude = fix.longitude)
            ToiDemoData.updateSelectedPickup(pickup)
            pickupSource = ToiPickupSource.Gps
            // A human label is always present, even if reverse geocoding fails.
            pickupLabel = ToiPlaceLabels.UNKNOWN_PICKUP
            refreshLocalRoute()
            val reverse = geocoding.reverse(fix.latitude, fix.longitude).getOrNull()
            if (reverse != null) {
                pickupLabel = toiCompactPlaceLabel(reverse)
                    .takeIf { it.isNotBlank() }
                    ?: ToiPlaceLabels.UNKNOWN_PICKUP
            }
        } finally {
            pickupLocating = false
        }
    }

    /** Visible fallback when the runtime location permission is denied. */
    fun onPickupLocationDenied() {
        if (pickupSource != ToiPickupSource.Gps) {
            pickupSource = ToiPickupSource.Demo
        }
        showNotice("Chưa cấp quyền vị trí — đang dùng vị trí demo.")
    }

    fun markPickupPermissionRequested() {
        pickupPermissionRequested = true
    }

    /**
     * Nominatim search with the rider's query. Empty results and errors are
     * distinct states so the screen can keep saved places as "Địa điểm gợi ý".
     */
    suspend fun searchDestinations(query: String) {
        val text = query.trim()
        val generation = ++destinationSearchGeneration
        if (text.isEmpty()) {
            destinationSearchResults = emptyList()
            destinationSearchState = ToiDestinationSearchState.Idle
            return
        }
        destinationSearchResults = emptyList()
        destinationSearchState = ToiDestinationSearchState.Loading
        val result = geocoding.search(text)
        if (generation != destinationSearchGeneration) return
        val places = result.getOrNull().orEmpty()
        destinationSearchResults = places
        destinationSearchState = when {
            result.isFailure -> ToiDestinationSearchState.Error
            places.isEmpty() -> ToiDestinationSearchState.Empty
            else -> ToiDestinationSearchState.Results
        }
    }

    /** Applies a Nominatim hit and proceeds to booking. */
    fun chooseSearchDestination(place: ToiGeocodePlace) {
        if (!place.latitude.isFinite() || !place.longitude.isFinite()) return
        applyDropoff(
            point = GeoPoint(latitude = place.latitude, longitude = place.longitude),
            label = place.label.takeIf { it.isNotBlank() } ?: ToiPlaceLabels.UNKNOWN_DROPOFF,
        )
        destinationSearchState = ToiDestinationSearchState.Idle
        screen = ToiDemoScreen.BookingConfirm
    }

    /**
     * Refreshes the dropoff label through cached `/reverse`. A failure keeps
     * the existing human label; raw coordinates are never rendered as a label.
     */
    suspend fun refreshDropoffLabel() {
        val label = geocoding.reverse(dropoff.latitude, dropoff.longitude)
            .getOrNull()
            ?.let(::toiCompactPlaceLabel)
            ?.takeIf { it.isNotBlank() }
            ?: return
        dropoffLabel = label
    }

    fun chooseDestination(place: ToiPlace) {
        val label = if (place.subtitle.isBlank()) {
            place.title
        } else {
            "${place.title}, ${place.subtitle}"
        }
        val point = place.point
        if (point != null) {
            applyDropoff(point = point, label = label)
        } else {
            dropoffLabel = label
            distanceKm = place.distanceKm
        }
        screen = ToiDemoScreen.BookingConfirm
    }

    private fun applyDropoff(point: GeoPoint, label: String) {
        dropoff = point
        ToiDemoData.updateSelectedDropoff(point)
        dropoffLabel = label
        refreshLocalRoute()
    }

    /**
     * Local two-point geometry until Valhalla answers; every map reads the
     * same [pickup]/[dropoff] pair and route requests use the same points.
     */
    private fun refreshLocalRoute() {
        val distance = toiDistanceKm(pickup, dropoff)
        route = listOf(pickup, dropoff)
        distanceKm = distance
        routeDistanceKm = distance
        routeDurationSeconds = 0.0
        routeState = ToiRouteState.Idle
        routeSource = "local"
    }

    // ---------------------------------------------------------------------
    // Driver location telemetry (debug session only)
    // ---------------------------------------------------------------------

    /**
     * Uploads one real GPS fix roughly every 10 s while the driver is online
     * and a Driver session exists. Stops on offline/terminal. A denied
     * permission or failed fix keeps the bootstrap go-online location and
     * leaves [driverLocationIsDemo] true for the visible note.
     */
    fun startDriverLocationReporting(provider: ToiLocationProvider) {
        if (!isBackend || !driverOnline) return
        val reporter = driverLocationReporter ?: return
        if (driverLocationJob?.isActive == true) return
        driverLocationJob = workScope().launch {
            while (isActive && driverOnline) {
                if (tripStage == ToiTripStage.Completed) break
                val fix = provider.currentLocation(ToiLocationProvider.DEFAULT_TIMEOUT_MILLIS)
                    .getOrNull()
                    ?.takeIf { it.isValid }
                if (fix == null) {
                    driverLocationIsDemo = true
                } else {
                    val uploaded = reporter.report(fix)
                    driverLocationIsDemo = uploaded.isFailure
                    if (uploaded.isSuccess) {
                        driverMapPoint = GeoPoint(
                            latitude = fix.latitude,
                            longitude = fix.longitude,
                        )
                    }
                }
                if (!driverOnline) break
                delay(ToiDriverLocationReporter.PING_INTERVAL_MILLIS)
            }
        }
    }

    fun stopDriverLocationReporting() {
        driverLocationJob?.cancel()
        driverLocationJob = null
    }

    fun onDriverLocationDenied() {
        driverLocationIsDemo = true
        showNotice("Chưa cấp quyền vị trí — vị trí tài xế đang là demo.")
    }

    fun markDriverLocationPermissionRequested() {
        driverLocationPermissionRequested = true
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
        backendFare = null
        backendReceipt = null
        receiptState = ToiReceiptState.Idle
        ratedTripId = null
        dismissedOfferTripId = null
        offerSnapshotTripId = null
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
            stopDriverLocationReporting()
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
        role = ToiRole.Driver
        if (isBackend) {
            dismissedOfferTripId = backendOffer?.tripId
            backendOffer = null
            backendStatus = "Đang chờ chuyến mới…"
            ensureBackendPolling()
            showNotice("Đã bỏ qua trên màn hình; ưu đãi sẽ tự hết hạn trên backend.")
        } else {
            showNotice("Đã bỏ qua chuyến mẫu.")
        }
    }

    /**
     * Local mode just advances the stage. Backend mode records the arrival on
     * the authoritative Trip row; a failure keeps the pickup stage and never
     * fakes DRIVER_ARRIVED.
     */
    fun arrivePickup() {
        if (!isBackend) {
            if (tripStage == ToiTripStage.DriverAssigned) {
                tripStage = ToiTripStage.ArrivedPickup
            }
            return
        }

        if (tripStage != ToiTripStage.DriverAssigned && tripStage != ToiTripStage.ArrivedPickup) return
        if (backendBusy) return
        val snapshot = backendTrip
        val reservationId = snapshot?.reservationId
        val tripId = snapshot?.tripId ?: backendTripId
        if (snapshot == null || tripId.isNullOrBlank() || reservationId.isNullOrBlank()) {
            showNotice("Chưa có chuyến từ backend để báo đến.")
            refreshBackendOnce()
            return
        }
        if (snapshot.state !in ARRIVABLE_STATES) {
            backendStatus = "Đã ghi nhận điểm đón"
            tripStage = ToiTripStage.ArrivedPickup
            return
        }
        val client = backend ?: return
        val generation = backendGeneration
        backendBusy = true
        backendError = null
        backendStatus = "Đang báo đến điểm đón…"
        workScope().launch {
            try {
                val result = client.arrive(
                    tripId = tripId,
                    reservationId = reservationId,
                    matchingRound = snapshot.matchingRound,
                    expectedVersion = snapshot.statusVersion,
                )
                if (generation != backendGeneration) return@launch
                val arrived = result.getOrNull()
                if (arrived == null) {
                    backendError = backendErrorMessage(result.exceptionOrNull())
                    backendStatus = "Không báo được điểm đón"
                    showNotice("Không báo được điểm đón: $backendError")
                    refreshDriverSnapshotNow(client, generation)
                    return@launch
                }
                applyBackendSnapshot(arrived)
                tripStage = ToiTripStage.ArrivedPickup
                backendStatus = "Đã đến điểm đón"
                showNotice("Đã báo đến điểm đón.")
            } finally {
                if (generation == backendGeneration) backendBusy = false
            }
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
        val startable = snapshot.state == "READY_TO_START" ||
            (snapshot.state == "DRIVER_ARRIVED" && snapshot.isPaymentAuthorized)
        if (!startable) {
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
            stopDriverLocationReporting()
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
                refreshDriverEarnings(1)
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
            if (!driverOnline) {
                stopDriverLocationReporting()
                driverLocationIsDemo = true
            }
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
                    if (goingOnline) ensureBackendPolling()
                    if (!driverOnline) {
                        stopDriverLocationReporting()
                    }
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
        if (isBackend) ensureBackendPolling()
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
        ToiDemoData.resetSelectedLocations()
        pickup = ToiDemoData.pickup
        dropoff = ToiDemoData.dropoff
        pickupSource = ToiPickupSource.Demo
        pickupLocating = false
        pickupPermissionRequested = false
        destinationSearchGeneration += 1
        destinationSearchState = ToiDestinationSearchState.Idle
        destinationSearchResults = emptyList()
        stopDriverLocationReporting()
        driverLocationIsDemo = true
        driverLocationPermissionRequested = false
        driverMapPoint = null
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
        quoteRequestGeneration += 1
        appliedPromoCode = null
        promoError = null
        backendFare = null
        backendReceipt = null
        receiptState = ToiReceiptState.Idle
        ratedTripId = null
        ratingBusy = false
        historyState = ToiHistoryState.Idle
        historyNextCursor = null
        earningsState = ToiEarningsState.Idle
        earningsDays = 1
        earningsSummary = null
        earningsDaily = null
        backendRatingSummaryCount = 0
        dismissedOfferTripId = null
        offerSnapshotTripId = null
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
     * Sends the typed code to the server quote. The client never computes a
     * discount; [promoError] carries the server rejection when pricing fails.
     */
    fun applyPromoCode(raw: String) {
        val code = raw.trim().uppercase(Locale.US).takeIf { it.isNotEmpty() }
        if (code == null) {
            clearPromoCode()
            return
        }
        appliedPromoCode = code
        promoError = null
        if (!isBackend) {
            promoError = "Cần kết nối backend để áp dụng mã ưu đãi."
            return
        }
        workScope().launch { refreshQuote(code, preservePreview = true) }
    }

    /** Clears the code and re-quotes without it; no local discount is made up. */
    fun clearPromoCode() {
        val shouldRequote = appliedPromoCode != null && isBackend
        appliedPromoCode = null
        promoError = null
        if (shouldRequote) {
            workScope().launch { refreshQuote(null, preservePreview = true) }
        }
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
                    (selectedService.baseFare - localFareAmount).coerceAtLeast(0L)
                } else {
                    0L
                },
            )
        }
        val newCount = driverRatingCount + 1
        driverRating = ((driverRating * driverRatingCount) + safeRating) / newCount
        driverRatingCount = newCount

        if (isBackend) {
            submitBackendRating(safeRating, safeTip)
        }
    }

    /**
     * Posts the single rating allowed for this Trip. Local feedback is kept
     * optimistically; a server rejection surfaces a notice without corrupting
     * the local receipt. Repeated submissions for the same trip are ignored.
     */
    private fun submitBackendRating(rating: Int, tip: Long) {
        val tripId = backendTripId ?: return
        if (backendTrip?.state != "COMPLETED") {
            showNotice("Chỉ đánh giá được chuyến đã hoàn tất.")
            return
        }
        if (ratedTripId == tripId) {
            showNotice("Chuyến này đã được đánh giá.")
            return
        }
        if (ratingRequestInFlight) return
        val client = backend ?: return
        val generation = backendGeneration
        ratingRequestInFlight = true
        ratingBusy = true
        workScope().launch {
            try {
                val result = client.rateRide(tripId, rating, tip)
                if (generation != backendGeneration) return@launch
                if (result.isSuccess) {
                    ratedTripId = tripId
                    refreshReceipt()
                } else {
                    val error = result.exceptionOrNull()
                    if (error is ToiBackendException && error.code == "RATING_CONFLICT") {
                        ratedTripId = tripId
                        showNotice("Chuyến này đã có đánh giá trước đó.")
                        refreshReceipt()
                    } else {
                        showNotice("Không gửi được đánh giá: ${backendErrorMessage(error)}")
                    }
                }
            } finally {
                ratingRequestInFlight = false
                if (generation == backendGeneration) ratingBusy = false
            }
        }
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
        if (isBackend && target in POLLED_SCREENS) ensureBackendPolling()
        if (isBackend && target == ToiDemoScreen.ActiveTrip) ensurePickupPin()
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
                    ToiDemoScreen.DriverHome -> pollDriverHomeOnce(client, generation)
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
                ToiDemoScreen.DriverHome -> pollDriverHomeOnce(client, generation)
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
            ToiDemoScreen.DriverHome -> pollDriverHomeOnce(client, generation)
            ToiDemoScreen.DriverOffer -> pollOfferOnce(client, generation)
            ToiDemoScreen.DriverPickup,
            ToiDemoScreen.DriverInTrip,
            -> pollDriverOnce(client, generation)
            else -> pollRiderOnce(client, generation)
        }
    }

    private fun launchBookingCreate() {
        if (!isBackend) return
        val client = backend ?: return
        val generation = backendGeneration
        val key = bookingIdempotencyKey
        val serviceTier = toiQuoteServiceTier(selectedServiceIndex)
        val selectedPaymentMethod = toiQuotePaymentMethod(paymentMethod)
        workScope().launch {
            val result = client.createRide(
                pickup = pickup,
                dropoff = dropoff,
                idempotencyKey = key,
                serviceTier = serviceTier,
                paymentMethod = selectedPaymentMethod,
            )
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

    /**
     * Applies only a real Driver assignment. A DRIVER_RESERVED/MATCHING active
     * trip is pre-accept and must never mask the CURRENT offer, so it returns
     * false and the caller keeps looking for an offer.
     */
    private fun applyDriverAssignmentIfAny(active: ToiBackendTrip): Boolean {
        val mapped = mapBackendTripStage(active.state, active.arrivedAt)
        if (mapped !in DRIVER_ASSIGNED_STAGES) return false
        backendTripId = active.tripId
        applyBackendSnapshot(active)
        backendOffer = null
        when (mapped) {
            ToiTripStage.DriverAssigned,
            ToiTripStage.ArrivedPickup,
            -> {
                screen = ToiDemoScreen.DriverPickup
                role = ToiRole.Driver
            }
            ToiTripStage.InTrip -> {
                screen = ToiDemoScreen.DriverInTrip
                role = ToiRole.Driver
            }
            else -> Unit
        }
        return true
    }

    /**
     * True when [offer]'s authoritative Driver snapshot is already the one
     * applied to [backendTrip].
     *
     * One definition, read by both [hydrateOfferSnapshot]'s early return and the
     * offer-poll fare reset, so the two can never disagree about whether the
     * snapshot is current. They did disagree: the poll cleared [backendFare]
     * unconditionally and then skipped the hydrate that would have restored it,
     * so [fareAmount]/[fareLabel] silently fell back to the local demo fare on
     * every tick for a still-current offer, and the fare a Driver saw depended on
     * which tick happened to be mid-flight.
     */
    private fun offerSnapshotIsCurrent(offer: ToiBackendOffer): Boolean =
        offerSnapshotTripId == offer.tripId && backendTrip?.tripId == offer.tripId

    /**
     * DriverOfferDto carries no pickup/dropoff/fare, so hydrate the offer UI
     * from the authoritative Driver snapshot. A failed fetch leaves the local
     * demo labels/fare in place; the next poll retries for this offer.
     */
    private suspend fun hydrateOfferSnapshot(
        client: ToiBackendClient,
        offer: ToiBackendOffer,
        generation: Int,
    ) {
        if (offerSnapshotIsCurrent(offer)) return
        val snapshot = client.getDriverTrip(offer.tripId).getOrNull() ?: return
        if (generation != backendGeneration) return
        if (screen != ToiDemoScreen.DriverHome && screen != ToiDemoScreen.DriverOffer) return
        backendTripId = snapshot.tripId
        applyBackendSnapshot(snapshot)
        offerSnapshotTripId = snapshot.tripId
    }

    /**
     * DriverHome checks both authoritative surfaces. An assigned/in-progress
     * active ride still wins, but a pre-accept DRIVER_RESERVED trip does not
     * block a CURRENT offer: the offer always opens DriverOffer.
     */
    private suspend fun pollDriverHomeOnce(client: ToiBackendClient, generation: Int) {
        if (generation != backendGeneration || screen != ToiDemoScreen.DriverHome) return

        val activeResult = client.getDriverActiveRide()
        val offerResult = if (driverOnline) client.getOffer() else null
        if (generation != backendGeneration || screen != ToiDemoScreen.DriverHome) return

        val active = activeResult.getOrNull()
        val activeError = activeResult.exceptionOrNull()
        if (active != null && applyDriverAssignmentIfAny(active)) {
            ensureBackendPolling()
            return
        }

        val offer = offerResult?.getOrNull()
        val offerError = offerResult?.exceptionOrNull()
        val currentOffer = offer?.takeIf {
            !it.state.equals("EXPIRED", ignoreCase = true) &&
                it.tripId != dismissedOfferTripId
        }
        if (currentOffer != null) {
            // Prefer the dedicated Driver snapshot; fall back to the active
            // reserved snapshot only when that fetch fails. Never keep a
            // previous trip's labels/fare for a different offer.
            if (backendTrip?.tripId != currentOffer.tripId) {
                backendTrip = null
                backendTripId = null
            }
            // Only a changed offer identity may invalidate the server fare; a
            // re-poll of the offer already hydrated must keep it.
            if (!offerSnapshotIsCurrent(currentOffer)) {
                backendFare = null
            }
            hydrateOfferSnapshot(client, currentOffer, generation)
            if (generation != backendGeneration || screen != ToiDemoScreen.DriverHome) return
            if (offerSnapshotTripId != currentOffer.tripId && active != null) {
                backendTripId = active.tripId
                applyBackendSnapshot(active)
            }
            backendError = null
            backendOffer = currentOffer
            backendStatus = "Có chuyến mới"
            screen = ToiDemoScreen.DriverOffer
            role = ToiRole.Driver
            return
        }

        if (active != null) {
            backendTripId = active.tripId
            applyBackendSnapshot(active)
            backendOffer = null
        }
        if (offer != null && offer.state.equals("EXPIRED", ignoreCase = true)) {
            backendStatus = "Chuyến mời đã hết hạn"
            return
        }
        if (offer == null && offerResult != null && offerError == null) {
            dismissedOfferTripId = null
            offerSnapshotTripId = null
        }
        if (!driverOnline) {
            backendStatus = "Bạn đã ngoại tuyến"
            return
        }
        if (offerError != null && active == null) {
            markBackendPollFailure(offerError, "Không tải được chuyến mới")
            return
        }
        if (activeError != null && active == null &&
            !(activeError is ToiBackendException && activeError.code == "ACTIVE_TRIP_NOT_FOUND")
        ) {
            markBackendPollFailure(activeError, "Mất kết nối — đang thử lại…")
            return
        }
        backendError = null
        backendOffer = null
        if (active == null) {
            backendStatus = "Đang chờ chuyến mới…"
        }
    }

    private suspend fun pollOfferOnce(client: ToiBackendClient, generation: Int) {
        // An assignment can arrive while the offer screen is open (accept on
        // another driver surface). Only a real assignment wins; the reserved
        // trip backing this offer must not clear backendOffer.
        val active = client.getDriverActiveRide().getOrNull()
        if (generation != backendGeneration) return
        if (screen != ToiDemoScreen.DriverOffer) return
        if (active != null && applyDriverAssignmentIfAny(active)) {
            ensureBackendPolling()
            return
        }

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
        if (offer != null && !offer.state.equals("EXPIRED", ignoreCase = true)) {
            if (backendTrip?.tripId != offer.tripId) {
                backendTrip = null
                backendTripId = null
            }
            // Same rule as the DriverHome poll: keep the server fare while the
            // offer identity is unchanged.
            if (!offerSnapshotIsCurrent(offer)) {
                backendFare = null
            }
            hydrateOfferSnapshot(client, offer, generation)
            if (generation != backendGeneration || screen != ToiDemoScreen.DriverOffer) return
        } else if (offer == null) {
            offerSnapshotTripId = null
        }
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
        val mapped = mapBackendTripStage(snapshot.state, snapshot.arrivedAt)
        backendTrip = snapshot
        backendTripId = snapshot.tripId
        backendStage = snapshot.state
        backendError = null
        snapshot.resolvedFare?.let { backendFare = it }
        if (ratedTripId != null && ratedTripId != snapshot.tripId) {
            ratedTripId = null
        }
        if (backendReceipt != null && backendReceipt?.tripId != snapshot.tripId) {
            backendReceipt = null
            receiptState = ToiReceiptState.Idle
        }
        // No latch: a rescue revokes the pickup context while `arrivedAt` is still
        // set, so a sticky ArrivedPickup would keep claiming a driver is waiting.
        tripStage = mapped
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
                stopDriverLocationReporting()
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
                stopDriverLocationReporting()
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
            ToiDemoScreen.DriverHome,
            ToiDemoScreen.DriverOffer,
            ToiDemoScreen.DriverPickup,
            ToiDemoScreen.DriverInTrip,
        )
        val PIN_STATES = setOf("DRIVER_ACCEPTED", "READY_TO_START")
        val ARRIVABLE_STATES = setOf("DRIVER_ACCEPTED", "READY_TO_START")
        val DRIVER_ASSIGNED_STAGES = setOf(
            ToiTripStage.DriverAssigned,
            ToiTripStage.ArrivedPickup,
            ToiTripStage.InTrip,
        )
        val TERMINAL_TRIP_STATES = setOf("COMPLETED", "CANCELLED", "MATCH_FAILED")
        const val HISTORY_ID_BASE = 10_000L
        const val MAX_EARNINGS_DAYS = 365
    }
}
