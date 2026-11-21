package dev.ridehailing.mobile.presentation.map

import androidx.compose.ui.graphics.Color
import dev.ridehailing.mobile.domain.map.GeoPoint

/**
 * Centralized map appearance and tile-source configuration for the Calm
 * Mobility map experience (W14 map slice).
 *
 * Rules:
 * - Changing the tile source, attribution, or demo camera lives HERE and never
 *   requires touching domain, CreateRide, or business ViewModels.
 * - Marker visuals are differentiated by shape/structure and label, never by
 *   color alone; colors come from the approved Calm Mobility tokens.
 * - OpenFreeMap is a public tile service: no API key, no secret, no billing.
 */
object RideMapStyle {

    /** OpenFreeMap light style (public vector tiles, no API key). */
    const val STYLE_URI = "https://tiles.openfreemap.org/styles/positron"

    /** Required data attribution, also surfaced by the map attribution control. */
    const val ATTRIBUTION = "© OpenStreetMap contributors"

    /** Demo camera: the canonical HCMC demo coordinates used across the app fixtures. */
    val DEMO_CENTER = GeoPoint(latitude = 10.772000, longitude = 106.698000)
    const val DEMO_ZOOM = 12.0

    /** Calm Mobility Primary — pickup marker fill. */
    val PickupColor = Color(0xFF176459)

    /** Calm Mobility Ink — dropoff marker ring, structurally distinct from pickup. */
    val DropoffColor = Color(0xFF182A2B)

    /** Calm Mobility Error — used for the map-unavailable state (with icon + text, never color alone). */
    val MapErrorColor = Color(0xFFB42318)

    /** Calm Mobility Outline — marker casing/white rings. */
    val MarkerCasingColor = Color(0xFFFFFFFF)
}
