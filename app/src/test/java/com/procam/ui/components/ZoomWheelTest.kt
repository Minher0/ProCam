package com.procam.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomWheelTest {
    @Test fun rubberBandResistsMoreAndMoreAndNeverPassesItsLimit() {
        val r = ZoomWheelDriver.Companion
        assertEquals(0f, r.rubber(0f), 0f)
        // Half the travel at first.
        assertEquals(0.005f, r.rubber(0.01f), 0.0005f)
        // Growing resistance, bounded, symmetric.
        assertTrue(r.rubber(0.5f) - r.rubber(0.4f) < r.rubber(0.1f) - r.rubber(0f))
        assertTrue(r.rubber(100f) < 0.25f)
        assertEquals(-r.rubber(0.3f), r.rubber(-0.3f), 1e-6f)
    }

    @Test fun unrubberUndoesRubber() {
        val r = ZoomWheelDriver.Companion
        for (x in listOf(-0.6f, -0.1f, 0f, 0.05f, 0.3f, 1f)) {
            assertEquals(x, r.unrubber(r.rubber(x)), 1e-4f)
        }
    }
}
