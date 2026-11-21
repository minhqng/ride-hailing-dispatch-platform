package dev.ridehailing.mobile.presentation.map

/**
 * Readiness of the map style/tile pipeline as observed from the real renderer
 * state (W14 map slice). Feedback is communicated with text, never color alone.
 */
enum class RideMapReadiness {
    /** Style is being fetched/installed (initial or retry). */
    LOADING,

    /** Style and initial content loaded; visible tiles may still be pending. */
    READY,

    /** Renderer reported a style/content failure; caller can offer retry and fallback. */
    UNAVAILABLE,
}
