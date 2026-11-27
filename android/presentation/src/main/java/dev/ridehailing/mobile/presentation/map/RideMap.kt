package dev.ridehailing.mobile.presentation.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.overlay.ExpandingAttributionButton
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.util.DpPadding
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position

/**
 * The real native MapLibre map (W14 map slice) rendering OpenFreeMap vector
 * tiles, wrapped so the rest of the app never imports MapLibre types.
 *
 * Responsibilities (visualization + coordinate INPUT only — never trip
 * authority):
 *
 * - Renders the [RideMapStyle.STYLE_URI] vector style and the required data
 *   attribution over the surface.
 * - Reports style readiness through [onReadinessChange]; the caller owns the
 *   offline/fallback UX (text + retry, never color-only).
 * - Reports taps as validated domain [GeoPoint]s through [onMapTap]; invalid
 *   taps (non-finite, out-of-range latitude) are ignored, not rounded.
 * - Draws the pickup and dropoff markers so each is distinguishable by shape
 *   and structure, never by color alone (pickup: solid disc with casing;
 *   dropoff: ring with a white core).
 * - Draws an optional route polyline (dark casing plus colored line) beneath
 *   the markers, nearby driver discs (small, muted), pickup/dropoff markers,
 *   and the driver marker (largest, dark casing plus bright core) on top.
 * - Seeds the camera from [initialCenter]/[initialZoom] when supplied; else
 *   fits a simple Web-Mercator bounds of route + driver, preserving the demo
 *   camera when neither is present. A late seed is applied once unless the
 *   rider has already moved the camera.
 *
 * Selection values live in the trip ViewModel and survive Activity recreation.
 * Camera continuity across renderer disposal/retry is not guaranteed; a new
 * renderer may use the initial camera. Style readiness is not tile completion.
 */
@Composable
public fun RideMap(
    pickup: GeoPoint?,
    dropoff: GeoPoint?,
    onMapTap: (GeoPoint) -> Unit,
    modifier: Modifier = Modifier,
    contentDescription: String = "",
    onReadinessChange: ((RideMapReadiness) -> Unit)? = null,
    route: List<GeoPoint> = emptyList(),
    driver: GeoPoint? = null,
    currentLocation: GeoPoint? = null,
    nearbyDrivers: List<GeoPoint> = emptyList(),
    routeColor: Color = RideMapStyle.RouteColor,
    initialCenter: GeoPoint? = null,
    initialZoom: Double? = null,
    /**
     * Explicit camera recenter request. [recenterSignal] must change for the
     * camera to move, so ordinary recomposition never steals a rider gesture.
     */
    recenterTarget: GeoPoint? = null,
    recenterSignal: Int = 0,
    recenterZoom: Double = 15.0,
    /**
     * Camera viewport insets. A floating sheet uses the bottom inset so the
     * real location marker is centered in the visible map area, not hidden
     * behind the sheet.
     */
    cameraTopPadding: Dp = 0.dp,
    cameraBottomPadding: Dp = 0.dp,
    /** Keeps the required attribution control above a floating sheet. */
    attributionBottomPadding: Dp = 0.dp,
    currentLocationColor: Color = RideMapStyle.CurrentLocationColor,
) {
    val latestOnTap by rememberUpdatedState(onMapTap)
    val latestRecenterTarget by rememberUpdatedState(recenterTarget)
    val cameraPadding = remember(cameraTopPadding, cameraBottomPadding) {
        DpPadding(top = cameraTopPadding, bottom = cameraBottomPadding)
    }
    // A unique style session prevents MapLibre from reusing a style instance
    // whose custom layers leaked from a previously disposed map screen.
    val styleSession = remember { System.nanoTime() }

    val cameraSeed = remember(
        route,
        driver,
        currentLocation,
        initialCenter,
        initialZoom,
        cameraPadding,
    ) {
        rideMapCameraSeed(
            route = route,
            driver = driver,
            initialCenter = initialCenter,
            initialZoom = initialZoom,
            currentLocation = currentLocation,
        ).copy(padding = cameraPadding)
    }

    val mapState = rememberMapState(
        baseStyle = BaseStyle.Uri(uri = RideMapStyle.STYLE_URI + "?session=" + styleSession),
        initialCameraPosition = cameraSeed,
    ) {
        RideMapRoute(route = route, routeColor = routeColor)
        RideMapMarkers(
            pickup = pickup,
            dropoff = dropoff,
            driver = driver,
            currentLocation = currentLocation,
            nearbyDrivers = nearbyDrivers,
            currentLocationColor = currentLocationColor,
        )
    }

    // The initial camera only seeds a newly created map. If route/driver data
    // arrives later, apply the recalculated seed once; never steal the camera
    // after the rider has moved it.
    val appliedCameraSeed = remember(mapState) { CameraSeedTracker(cameraSeed) }
    LaunchedEffect(mapState, cameraSeed) {
        if (appliedCameraSeed.value != cameraSeed) {
            appliedCameraSeed.value = cameraSeed
            if (!mapState.isClosed &&
                mapState.cameraMoveReason != CameraMoveReason.Gesture
            ) {
                mapState.setCameraPosition(cameraSeed)
            }
        }
    }

    // An explicit recenter moves the camera exactly once per signal, even if
    // the rider had previously panned away. The real fix stays the target.
    LaunchedEffect(mapState, recenterSignal) {
        if (recenterSignal > 0 && !mapState.isClosed) {
            latestRecenterTarget?.let { target ->
                mapState.setCameraPosition(
                    CameraPosition(
                        center = Position(
                            longitude = target.longitude,
                            latitude = target.latitude,
                        ),
                        zoom = recenterZoom,
                        padding = cameraPadding,
                    )
                )
            }
        }
    }

    // Surfaces the renderer's real style state as the readiness signal that the
    // offline/fallback UX keys off (never a fabricated delay).
    LaunchedEffect(mapState) {
        snapshotFlow { mapState.style.loadState }
            .collect { loadState ->
                val readiness = when (loadState) {
                    StyleLoadState.Ready -> RideMapReadiness.READY
                    is StyleLoadState.Failed -> RideMapReadiness.UNAVAILABLE
                    else -> RideMapReadiness.LOADING
                }
                onReadinessChange?.invoke(readiness)
            }
    }

    val mapSemantics = if (contentDescription.isNotBlank()) {
        Modifier.semantics { this.contentDescription = contentDescription }
    } else {
        Modifier
    }

    MaplibreMap(
        state = mapState,
        modifier = modifier.then(mapSemantics),
        interactions =
            MapInteractions {
                callbacks {
                    click {
                        onEvent { event ->
                            val tapped = event.position
                            if (tapped == null) {
                                ClickResult.Pass
                            } else {
                                MapCoordinates.fromTap(
                                    latitude = tapped.latitude,
                                    longitude = tapped.longitude,
                                )?.let(latestOnTap)
                                // A tap over an invalid location is still handled
                                // (ignored), not passed deeper into selected features.
                                ClickResult.Consume
                            }
                        }
                    }
                }
            },
    ) {
        // Required data attribution over the map surface.
        Box(modifier = Modifier.fillMaxSize()) {
            ExpandingAttributionButton(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = attributionBottomPadding),
            )
        }
    }
}

/**
 * Route polyline on the current style: a wide dark casing under a narrower
 * colored line, both from a single GeoJSON LineString source. Composed before
 * the markers so endpoints and cars always paint above the route.
 */
@Composable
private fun RideMapRoute(route: List<GeoPoint>, routeColor: Color) {
    if (route.size < 2) return
    val source = rememberGeoJsonSource(
        GeoJsonData.Features(
            Feature(
                geometry = LineString(route.map(::toPosition)),
                properties = null,
            ),
        ),
    )
    LineLayer(
        id = "rider-route-casing",
        source = source,
        width = const(9.dp),
        color = const(RideMapStyle.RouteCasingColor),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
    LineLayer(
        id = "rider-route-line",
        source = source,
        width = const(6.dp),
        color = const(routeColor),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
}

/**
 * Pickup/dropoff/driver markers on the current style. Distinctness is
 * structural (pickup: solid disc with casing; dropoff: ring with white core;
 * driver: largest marker with dark casing and bright core; nearby: smallest
 * muted disc) plus color redundancy, so status never relies on color alone.
 */
@Composable
private fun RideMapMarkers(
    pickup: GeoPoint?,
    dropoff: GeoPoint?,
    driver: GeoPoint?,
    currentLocation: GeoPoint?,
    nearbyDrivers: List<GeoPoint>,
    currentLocationColor: Color,
) {
    if (currentLocation != null) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(pointFeature(currentLocation)))
        // The Rider/Driver's own device fix: proud colored disc with white
        // casing and ink core, structurally distinct from trip pickup/dropoff.
        MarkerSourceLayers(
            id = "rider-current-location",
            source = source,
            discColor = currentLocationColor,
            discRadius = 10.dp,
            casingColor = RideMapStyle.MarkerCasingColor,
            casingRadius = 15.dp,
            coreColor = RideMapStyle.CurrentLocationCoreColor,
            coreRadius = 4.dp,
        )
    }
    if (nearbyDrivers.isNotEmpty()) {
        val source = rememberGeoJsonSource(
            GeoJsonData.Features(
                FeatureCollection(features = nearbyDrivers.map(::pointFeature)),
            ),
        )
        MarkerSourceLayers(
            id = "rider-nearby",
            source = source,
            discColor = RideMapStyle.NearbyDriverColor,
            discRadius = 4.dp,
            casingColor = RideMapStyle.MarkerCasingColor,
            casingRadius = 6.dp,
        )
    }
    if (pickup != null) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(pointFeature(pickup)))
        MarkerSourceLayers(
            id = "rider-pickup",
            source = source,
            discColor = RideMapStyle.PickupColor,
            discRadius = 8.dp,
            casingColor = RideMapStyle.DropoffColor,
            casingRadius = 12.dp,
            coreColor = RideMapStyle.MarkerCasingColor,
            coreRadius = 3.dp,
        )
    }
    if (dropoff != null) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(pointFeature(dropoff)))
        // Dropoff is an inverted ring: coral casing, white disc, ink core.
        MarkerSourceLayers(
            id = "rider-dropoff",
            source = source,
            discColor = RideMapStyle.MarkerCasingColor,
            discRadius = 10.dp,
            casingColor = RideMapStyle.PickupColor,
            casingRadius = 14.dp,
            coreColor = RideMapStyle.DropoffColor,
            coreRadius = 3.dp,
        )
    }
    if (driver != null) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(pointFeature(driver)))
        // Driver is the largest marker, but still a compact ink/coral/white disc.
        MarkerSourceLayers(
            id = "rider-driver",
            source = source,
            discColor = RideMapStyle.DriverColor,
            discRadius = 11.dp,
            casingColor = RideMapStyle.DriverCasingColor,
            casingRadius = 16.dp,
            coreColor = RideMapStyle.MarkerCasingColor,
            coreRadius = 4.dp,
        )
    }
}

private fun toPosition(point: GeoPoint) =
    Position(longitude = point.longitude, latitude = point.latitude)

private fun pointFeature(point: GeoPoint) =
    Feature(
        geometry = Point(toPosition(point)),
        properties = null,
    )

/**
 * One marker rendered from [source]: white casing, colored disc, optional
 * bright core. Each layer is registered separately so a single marker update
 * never rebuilds the other marker.
 */
@Composable
private fun MarkerSourceLayers(
    id: String,
    source: GeoJsonSource,
    discColor: Color,
    discRadius: androidx.compose.ui.unit.Dp,
    casingColor: Color,
    casingRadius: androidx.compose.ui.unit.Dp,
    coreColor: Color? = null,
    coreRadius: androidx.compose.ui.unit.Dp = 0.dp,
) {
    CircleLayer(
        id = "$id-casing",
        source = source,
        radius = const(casingRadius),
        color = const(casingColor),
    )
    CircleLayer(
        id = "$id-disc",
        source = source,
        radius = const(discRadius),
        color = const(discColor),
    )
    if (coreColor != null) {
        CircleLayer(
            id = "$id-core",
            source = source,
            radius = const(coreRadius),
            color = const(coreColor),
        )
    }
}

/** Remembers the last camera seed so only genuine changes move the camera. */
private class CameraSeedTracker(var value: CameraPosition)
