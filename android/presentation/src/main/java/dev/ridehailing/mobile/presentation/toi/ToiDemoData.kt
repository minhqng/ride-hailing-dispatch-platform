package dev.ridehailing.mobile.presentation.toi

import dev.ridehailing.mobile.domain.map.GeoPoint

/** Synthetic demo data for the TỚI design preview, set in Hà Nội. */
object ToiDemoData {
    // East bank of Hoàn Kiếm Lake, on Đinh Tiên Hoàng: a roadside pickup
    // point, not the lake center.
    private val demoSamplePickup = GeoPoint(latitude = 21.0285, longitude = 105.8538)
    private val demoSampleDropoff = GeoPoint(latitude = 21.0313, longitude = 105.8128)

    @Volatile
    private var selectedPickup = demoSamplePickup

    @Volatile
    private var selectedDropoff = demoSampleDropoff

    /**
     * Last selected points, shared with the demo screens that still read
     * [ToiDemoData] directly. They default to the labelled Hà Nội fallback and
     * only change after a real GPS fix or an explicit destination selection.
     */
    val currentLocation: GeoPoint
        get() = selectedPickup
    val pickup: GeoPoint
        get() = selectedPickup
    val dropoff: GeoPoint
        get() = selectedDropoff
    val driver = GeoPoint(latitude = 21.0245, longitude = 105.8490)

    fun updateSelectedPickup(point: GeoPoint) {
        selectedPickup = point
    }

    fun updateSelectedDropoff(point: GeoPoint) {
        selectedDropoff = point
    }

    fun resetSelectedLocations() {
        selectedPickup = demoSamplePickup
        selectedDropoff = demoSampleDropoff
    }

    val nearbyCars = listOf(
        GeoPoint(latitude = 21.0315, longitude = 105.8560),
        GeoPoint(latitude = 21.0250, longitude = 105.8470),
        GeoPoint(latitude = 21.0265, longitude = 105.8585),
        GeoPoint(latitude = 21.0330, longitude = 105.8480)
    )

    val route = listOf(
        pickup, // Hồ Hoàn Kiếm
        GeoPoint(latitude = 21.0288, longitude = 105.8470),
        GeoPoint(latitude = 21.0298, longitude = 105.8390),
        GeoPoint(latitude = 21.0308, longitude = 105.8280),
        GeoPoint(latitude = 21.0310, longitude = 105.8190),
        dropoff // Lotte Center
    )

    const val DRIVER_NAME = "Nguyễn Minh"
    const val DRIVER_INITIALS = "NM"
    const val DRIVER_RATING = "4.9"
    const val CAR = "Toyota Vios · Trắng"
    const val PLATE = "29A-123.45"
    const val ETA = "3 phút"
    const val FARE = "55.000đ"
    const val PICKUP_LABEL = "Hồ Hoàn Kiếm, Quận Hoàn Kiếm"
    const val DROPOFF_LABEL = "Lotte Center, Quận Ba Đình"
}
