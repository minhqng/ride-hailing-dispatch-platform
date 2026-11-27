package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.geocode.NominatimReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.geocode.ReverseGeocoder

/**
 * Reverse-geocoding seam for the Home location pill. The production
 * implementation uses the shared Nominatim helper; tests substitute a fake so
 * no socket is opened and no placeholder label is invented.
 */
fun interface RiderHomePlaceLabelProvider {
    /** Returns a real human place label, or a failure when unavailable. */
    suspend fun labelFor(point: GeoPoint): Result<PlaceLabel>
}

/**
 * Real reverse geocoder for the Home pill.
 *
 * The pill wants the most specific real label available (house/street, ward or
 * district). When Nominatim only returns a numeric fragment, [PlaceLabel.text]
 * is null and the UI shows its neutral "Vị trí hiện tại" fallback instead of a
 * raw number. The shared [NominatimReverseGeocoder] owns the 5s timeout, the
 * production User-Agent and the rounded-coordinate LRU cache.
 */
class NominatimRiderHomePlaceLabelProvider(
    private val geocoder: ReverseGeocoder = NominatimReverseGeocoder()
) : RiderHomePlaceLabelProvider {

    override suspend fun labelFor(point: GeoPoint): Result<PlaceLabel> =
        geocoder.reverse(point)
}

/**
 * Location-pill copy. A real [RiderHomeLocationState.Available] label is used
 * verbatim only when it is a human place label; numeric-only or missing labels
 * fall back to "Vị trí hiện tại" so a geocode fragment can never reach the pill.
 */
internal fun riderHomeLocationText(state: RiderHomeLocationState): String = when (state) {
    is RiderHomeLocationState.Available ->
        state.label?.takeIf { label -> label.any { it.isLetter() } } ?: "Vị trí hiện tại"
    is RiderHomeLocationState.Locating -> "Đang định vị…"
    is RiderHomeLocationState.PermissionDenied -> "Bật vị trí"
    is RiderHomeLocationState.Unavailable -> "Chưa có vị trí"
    RiderHomeLocationState.Idle -> "Đang định vị…"
}
