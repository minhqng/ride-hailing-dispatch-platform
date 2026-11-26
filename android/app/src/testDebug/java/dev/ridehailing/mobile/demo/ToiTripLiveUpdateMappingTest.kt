package dev.ridehailing.mobile.demo

import dev.ridehailing.mobile.notification.ToiTripLiveUpdateNotifier.Stage
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiTripStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pure mapping policy for the ongoing live notification. No Android framework
 * is needed: the test only asserts which screen/stage pairs may post and which
 * must cancel the notification.
 */
class ToiTripLiveUpdateMappingTest {
    @Test
    fun `rider active trip maps every live stage`() {
        assertEquals(
            Stage.Assigned,
            toiLiveStageFor(ToiDemoScreen.ActiveTrip, ToiTripStage.DriverAssigned),
        )
        assertEquals(
            Stage.ArrivedPickup,
            toiLiveStageFor(ToiDemoScreen.ActiveTrip, ToiTripStage.ArrivedPickup),
        )
        assertEquals(
            Stage.InTrip,
            toiLiveStageFor(ToiDemoScreen.ActiveTrip, ToiTripStage.InTrip),
        )
    }

    @Test
    fun `pre-match, terminal and post-trip screens cancel`() {
        assertNull(toiLiveStageFor(ToiDemoScreen.Matching, ToiTripStage.Searching))
        assertNull(toiLiveStageFor(ToiDemoScreen.ActiveTrip, ToiTripStage.Completed))
        assertNull(toiLiveStageFor(ToiDemoScreen.ActiveTrip, ToiTripStage.Idle))
        assertNull(toiLiveStageFor(ToiDemoScreen.TripComplete, ToiTripStage.Completed))
        assertNull(toiLiveStageFor(ToiDemoScreen.DriverComplete, ToiTripStage.Completed))
        assertNull(toiLiveStageFor(ToiDemoScreen.DriverOffer, ToiTripStage.Idle))
    }

    @Test
    fun `driver screens only post stages consistent with the visible trip`() {
        assertEquals(
            Stage.Assigned,
            toiLiveStageFor(ToiDemoScreen.DriverPickup, ToiTripStage.DriverAssigned),
        )
        assertEquals(
            Stage.ArrivedPickup,
            toiLiveStageFor(ToiDemoScreen.DriverPickup, ToiTripStage.ArrivedPickup),
        )
        assertNull(toiLiveStageFor(ToiDemoScreen.DriverPickup, ToiTripStage.InTrip))
        assertEquals(
            Stage.InTrip,
            toiLiveStageFor(ToiDemoScreen.DriverInTrip, ToiTripStage.InTrip),
        )
        assertNull(toiLiveStageFor(ToiDemoScreen.DriverInTrip, ToiTripStage.DriverAssigned))
    }
}
