package dev.ridehailing.mobile.presentation.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.map.GeoPoint
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.overlay.ExpandingAttributionButton
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Feature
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
) {
    val latestOnTap by rememberUpdatedState(onMapTap)

    val mapState = rememberMapState(
        baseStyle = BaseStyle.Uri(uri = RideMapStyle.STYLE_URI),
        initialCameraPosition =
            CameraPosition(
                center = Position(
                    longitude = RideMapStyle.DEMO_CENTER.longitude,
                    latitude = RideMapStyle.DEMO_CENTER.latitude,
                ),
                zoom = RideMapStyle.DEMO_ZOOM,
            ),
    ) {
        RideMapMarkers(pickup = pickup, dropoff = dropoff)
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
                modifier = Modifier.align(Alignment.BottomEnd),
            )
        }
    }
}

/**
 * Pickup/dropoff markers on the current style. Distinctness is structural
 * (pickup: solid disc with casing; dropoff: large ring with white core) plus
 * color redundancy from the Calm Mobility tokens, so status never relies on
 * color alone.
 */
@Composable
private fun RideMapMarkers(pickup: GeoPoint?, dropoff: GeoPoint?) {
    if (pickup != null) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(pointFeature(pickup)))
        MarkerSourceLayers(
            id = "rider-pickup",
            source = source,
            discColor = RideMapStyle.PickupColor,
            discRadius = 9.dp,
            casingColor = RideMapStyle.MarkerCasingColor,
            casingRadius = 13.dp,
        )
    }
    if (dropoff != null) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(pointFeature(dropoff)))
        // Dropoff uses an inverted structure: wide casing, dark ring, white core.
        MarkerSourceLayers(
            id = "rider-dropoff",
            source = source,
            discColor = RideMapStyle.DropoffColor,
            discRadius = 11.dp,
            casingColor = RideMapStyle.MarkerCasingColor,
            casingRadius = 15.dp,
            coreColor = RideMapStyle.MarkerCasingColor,
            coreRadius = 4.dp,
        )
    }
}

private fun pointFeature(point: GeoPoint) =
    Feature(
        geometry = Point(
            Position(longitude = point.longitude, latitude = point.latitude),
        ),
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
