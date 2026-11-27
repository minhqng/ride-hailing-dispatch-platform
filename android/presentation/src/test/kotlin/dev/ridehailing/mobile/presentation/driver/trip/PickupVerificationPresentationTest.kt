package dev.ridehailing.mobile.presentation.driver.trip

import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-W12-04: the canonical verification states map to distinct, understandable
 * presentation states without inventing transport semantics.
 */
class PickupVerificationPresentationTest {

    @Test
    fun editingAndSubmittingAreDistinct() {
        val editing = PickupVerificationState.Unverified.toPresentation()
        val submitting = PickupVerificationState.Verifying.toPresentation()

        assertEquals(PickupVerificationUiStatus.EDITING, editing.status)
        assertEquals(PickupVerificationUiStatus.SUBMITTING, submitting.status)
        assertTrue(editing.acceptsPinEntry)
        assertFalse(submitting.acceptsPinEntry)
        assertEquals("Chưa xác minh", editing.chipLabel)
        assertEquals("Chưa xác minh", submitting.chipLabel)
    }

    @Test
    fun verifiedOnlyStateAllowsStart() {
        val verified = PickupVerificationState.Verified("challenge-1", "2026-11-25T00:00:00Z").toPresentation()
        assertEquals(PickupVerificationUiStatus.VERIFIED, verified.status)
        assertTrue(verified.isVerified)
        assertEquals("Đã xác minh", verified.chipLabel)
        assertFalse(verified.acceptsPinEntry)
    }

    @Test
    fun wrongLockedExpiredRevokedAndRefreshingAreDistinctAndUnverified() {
        val states = mapOf(
            PickupVerificationState.Failed("rejected") to PickupVerificationUiStatus.WRONG,
            PickupVerificationState.Locked(30) to PickupVerificationUiStatus.LOCKED,
            PickupVerificationState.Expired to PickupVerificationUiStatus.EXPIRED,
            PickupVerificationState.Revoked to PickupVerificationUiStatus.REVOKED,
            PickupVerificationState.Refreshing to PickupVerificationUiStatus.REFRESHING
        )

        val messages = mutableSetOf<String>()
        for ((state, expected) in states) {
            val presentation = state.toPresentation()
            assertEquals(expected, presentation.status)
            assertFalse(presentation.isVerified)
            assertEquals("Chưa xác minh", presentation.chipLabel)
            assertTrue(presentation.supportingText.isNotBlank())
            messages.add(presentation.supportingText)
        }
        assertEquals("Each failure state needs its own understandable message", 5, messages.size)
    }

    @Test
    fun onlyEditingAndWrongAcceptAPinRetry() {
        val retryable = listOf(
            PickupVerificationState.Unverified,
            PickupVerificationState.Failed("rejected")
        ).map { it.toPresentation().acceptsPinEntry }
        val blocked = listOf(
            PickupVerificationState.Verifying,
            PickupVerificationState.Verified("c", "t"),
            PickupVerificationState.Locked(30),
            PickupVerificationState.Expired,
            PickupVerificationState.Revoked,
            PickupVerificationState.Refreshing
        ).map { it.toPresentation().acceptsPinEntry }

        assertEquals(listOf(true, true), retryable)
        assertEquals(listOf(false, false, false, false, false, false), blocked)
    }
}
