package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ZoomPlanTest {

    // An ultra-wide (0.6x, zoom 1-2) and a main camera (1x, zoom 1-10) on separate IDs.
    private val cams = listOf(ZoomCamera("2", 0.6f, 1f, 2f), ZoomCamera("0", 1f, 1f, 10f))

    private fun choose(current: String, m: Float, canSwitch: Boolean = true) = ZoomPlan.choose(cams, current, m, canSwitch)!!

    @Test
    fun ultraWideOnlyBelowOne() {
        choose("2", 0.9f).let { assertEquals("2", it.first); assertEquals(1.5f, it.second, 1e-4f) }
        assertEquals("0" to 1f, choose("2", 1f))
        assertEquals("0" to 2f, choose("2", 2f))
    }

    @Test
    fun mainHandsOverBelowItsBaseWithAMargin() {
        assertEquals("0" to 1f, choose("0", 0.98f))
        assertEquals("2", choose("0", 0.9f).first)
    }

    @Test
    fun clampsToTheWholeRange() {
        assertEquals("2" to 1f, choose("0", 0.3f))
        assertEquals("0" to 10f, choose("2", 30f))
        assertEquals(0.6f..10f, ZoomPlan.range(cams))
    }

    @Test
    fun staysOnTheSameCameraWhileRecording() {
        assertEquals("2" to 2f, choose("2", 5f, canSwitch = false))
        assertEquals("0" to 1f, choose("0", 0.6f, canSwitch = false))
    }

    @Test
    fun ignoresCamerasOutsideThePlan() {
        assertNull(ZoomPlan.choose(cams, "3", 1f, true))
    }
}
