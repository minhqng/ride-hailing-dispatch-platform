package dev.ridehailing.mobile.domain.map

/**
 * Domain port for place search and route estimation abstraction (docs/02 §2.5, docs/04 §W3).
 * Keeps map provider details from leaking into domain or business ViewModels.
 */
interface MapPlaceRepository {
    // Narrow seam for map/provider operations deferred to W7+
}
