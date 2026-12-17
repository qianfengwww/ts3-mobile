package io.github.ts3mobile.app.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureRouteTrackerTest {
    @Test fun unchangedSelectionAndInputDoNotInvalidateForDeviceListOrErrorChanges() {
        val tracker = CaptureRouteTracker()
        assertTrue(tracker.update(-1, null) != null)
        repeat(10) { assertTrue(tracker.update(-1, null) == null) }
        assertFalse(tracker.update(2, null)!!.inputChanged)
        assertTrue(tracker.update(2, null) == null)
        assertTrue(tracker.update(2, 3)!!.inputChanged)
        assertTrue(tracker.update(2, 3) == null)
        assertTrue(tracker.update(-1, null)!!.inputChanged)
    }

    @Test fun settledSystemCallTransitionsTriggerChangeOnlyAfterSwitchingFinishes() {
        val tracker = CaptureRouteTracker()
        val initial = tracker.update(selectedRoute = 1, inputDevice = 10, systemCall = false, switching = false)
        assertTrue(initial != null)
        assertFalse(initial!!.systemCallChanged)

        // While route switching is in progress, do not trigger premature AudioRecord restarts
        assertTrue(tracker.update(selectedRoute = 1, inputDevice = 10, systemCall = true, switching = true) == null)

        // Once switching completes with systemCall = true, emit systemCallChanged once
        val enabled = tracker.update(selectedRoute = 1, inputDevice = 10, systemCall = true, switching = false)
        assertTrue(enabled != null)
        assertFalse(enabled!!.inputChanged)
        assertTrue(enabled.systemCallChanged)
        assertTrue(tracker.update(selectedRoute = 1, inputDevice = 10, systemCall = true, switching = false) == null)

        // Settling back to normal mode emits systemCallChanged once again
        val disabled = tracker.update(selectedRoute = 1, inputDevice = 10, systemCall = false, switching = false)
        assertTrue(disabled != null)
        assertFalse(disabled!!.inputChanged)
        assertTrue(disabled.systemCallChanged)
    }
}
