package dev.ridehailing.mobile.presentation.rider.activetrip

import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A retry draft built only from the canonical Trip the Rider already had.
 *
 * The failed Trip is the authority for the journey: "Đặt lại" re-offers the
 * same pickup/dropoff (and stops) instead of an empty form. Labels are carried
 * only when a real reverse-geocoded label was resolved; coordinates are the
 * source of truth and the booking side re-quotes from them.
 */
data class RiderRebookDraft(
    val pickup: GeoPoint,
    val dropoff: GeoPoint,
    val stops: List<GeoPoint> = emptyList(),
    val pickupLabel: String? = null,
    val dropoffLabel: String? = null,
    val stopLabels: List<String> = emptyList(),
)

/**
 * One-shot, process-local handoff for the "Đặt lại" action.
 *
 * The Rider trip screen and the booking form are separate destinations, so the
 * failed Trip's points must survive that navigation. The screen offers a draft
 * before leaving; the booking form consumes it exactly once (and must trigger a
 * fresh quote for the restored points). [offer] with null clears any stale
 * draft, so a failed Trip never leaks into an unrelated later booking.
 */
object RiderRebookHandoff {

    private val pending = MutableStateFlow<RiderRebookDraft?>(null)

    /** Observable so a form can react when a draft arrives while composed. */
    val pendingDraft: StateFlow<RiderRebookDraft?> = pending.asStateFlow()

    fun offer(draft: RiderRebookDraft?) {
        pending.value = draft
    }

    fun peek(): RiderRebookDraft? = pending.value

    /** Returns the pending draft once and clears it. */
    fun consume(): RiderRebookDraft? {
        val draft = pending.value
        pending.value = null
        return draft
    }
}
