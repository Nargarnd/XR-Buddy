package dev.nargarnd.xrbuddy.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeadTrackingReasonTest {
    @Test fun builtInTrackingHasNoReason() = assertNull(headTrackingReason("Beast", builtIn = true, appTracking = true))

    @Test fun appTrackingPointsToXrSpace() = assertEquals(
        "No built-in head tracking on Pro. For windows that stay in place, open XR Space.",
        headTrackingReason("Pro", builtIn = false, appTracking = true),
    )

    @Test fun noTrackingKeepsThePlainReason() = assertEquals("Not available on Luma Ultra", headTrackingReason("Luma Ultra", builtIn = false, appTracking = false))
}
