package dev.ridehailing.mobile.presentation.toi

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoute
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingClient
import java.text.NumberFormat
import java.util.Locale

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
 */
@Stable
class ToiDemoState(
    private val routingClient: ToiRoutingClient = ToiRoutingClient(),
) {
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

    var tripStage by mutableStateOf(ToiTripStage.Idle)
        private set
    var driverOnline by mutableStateOf(true)
        private set
    var driverIncomeToday by mutableLongStateOf(1_250_000L)
        private set
    var driverTripsToday by mutableIntStateOf(12)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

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

    fun navigate(target: ToiDemoScreen) {
        screen = target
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
        tripStage = ToiTripStage.Searching
        screen = ToiDemoScreen.Matching
    }

    fun assignDriver() {
        if (tripStage != ToiTripStage.Searching) return
        tripStage = ToiTripStage.DriverAssigned
        screen = ToiDemoScreen.ActiveTrip
        role = ToiRole.Rider
    }

    fun cancelTrip() {
        tripStage = ToiTripStage.Idle
        screen = ToiDemoScreen.RiderHome
        role = ToiRole.Rider
        showNotice("Đã huỷ chuyến.")
    }

    fun endRiderTrip() {
        tripStage = ToiTripStage.Completed
        addHistory()
        screen = ToiDemoScreen.TripComplete
    }

    fun acceptOffer() {
        tripStage = ToiTripStage.DriverAssigned
        screen = ToiDemoScreen.DriverPickup
        role = ToiRole.Driver
    }

    fun declineOffer() {
        screen = ToiDemoScreen.DriverHome
        showNotice("Đã bỏ qua chuyến mẫu.")
    }

    fun arrivePickup() {
        if (tripStage == ToiTripStage.DriverAssigned) {
            tripStage = ToiTripStage.ArrivedPickup
        }
    }

    fun startDriverTrip() {
        if (tripStage == ToiTripStage.DriverAssigned || tripStage == ToiTripStage.ArrivedPickup) {
            tripStage = ToiTripStage.InTrip
            screen = ToiDemoScreen.DriverInTrip
        }
    }

    fun completeDriverTrip() {
        if (tripStage != ToiTripStage.InTrip) return
        tripStage = ToiTripStage.Completed
        addHistory()
        driverIncomeToday += fareAmount
        driverTripsToday += 1
        screen = ToiDemoScreen.DriverComplete
    }

    fun openCurrentDriverTrip() {
        screen = when (tripStage) {
            ToiTripStage.Idle, ToiTripStage.Completed, ToiTripStage.Searching -> ToiDemoScreen.DriverOffer
            ToiTripStage.DriverAssigned, ToiTripStage.ArrivedPickup -> ToiDemoScreen.DriverPickup
            ToiTripStage.InTrip -> ToiDemoScreen.DriverInTrip
        }
        role = ToiRole.Driver
    }

    fun toggleDriverOnline() {
        driverOnline = !driverOnline
        showNotice(if (driverOnline) "Bạn đang trực tuyến." else "Bạn đã chuyển sang ngoại tuyến.")
    }

    fun switchToDriver() {
        role = ToiRole.Driver
        screen = ToiDemoScreen.DriverHome
    }

    fun switchToRider() {
        role = ToiRole.Rider
        screen = ToiDemoScreen.RiderHome
    }

    /** Center action on the rider bottom bar: start a new booking. */
    fun riderPrimaryAction() {
        role = ToiRole.Rider
        screen = ToiDemoScreen.DestinationSearch
    }

    /** Center action on the driver bottom bar: continue the trip or find a passenger. */
    fun driverPrimaryAction() {
        role = ToiRole.Driver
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

    private fun addHistory() {
        history.add(
            0,
            ToiTripRecord(
                id = (history.maxOfOrNull { it.id } ?: 0L) + 1,
                pickup = pickupLabel,
                dropoff = dropoffLabel,
                fare = fareAmount,
                serviceTitle = selectedService.title,
                driverName = ToiDemoData.DRIVER_NAME,
                whenLabel = "Vừa xong",
            ),
        )
    }
}
