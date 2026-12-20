package com.procam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FramingTest {
    private val w = 240
    private val h = 320

    /** Sky over ground, optionally with a red disc of [radius] (frame widths) at [cx], [cy]. */
    private fun scene(cx: Float = -1f, cy: Float = -1f, radius: Float = 0.08f): IntArray = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val dx = (x + 0.5f) / w - cx
        val dy = ((y + 0.5f) - cy * h) / w
        when {
            dx * dx + dy * dy < radius * radius -> 0xFFD03020.toInt()
            y < h * 0.55f -> 0xFF7FB0E0.toInt()
            else -> 0xFF5A6E3A.toInt()
        }
    }

    private fun analyze(px: IntArray, maxZoom: Float = 4f): Framing.Plan? {
        val sal = Framing.saliency(listOf(Framing.grid(px, w, h)))
        return Framing.subject(sal)?.let { Framing.plan(it, maxZoom) }
    }

    @Test fun uniformSceneHasNoSubject() {
        val flat = IntArray(w * h) { 0xFF808080.toInt() }
        assertNull(Framing.subject(Framing.saliency(listOf(Framing.grid(flat, w, h)))))
    }

    @Test fun findsAnOffCentreSubjectAndAimsAtIt() {
        val found = analyze(scene(0.3f, 0.4f))
        assertNotNull(found)
        val plan = found!!
        val s = plan.subject
        assertTrue("subject $s should hold the disc", 0.3f in s.left..s.right && 0.4f in s.top..s.bottom)
        assertTrue("a small subject is brought closer: ${plan.zoom}", plan.zoom >= Framing.MIN_ZOOM_STEP)
        assertTrue("aim goes left, towards the disc: ${plan.aimX}", plan.aimX < 0.45f)
        // The whole subject stays in the new framing.
        val t = plan.target
        assertTrue(s.left >= t.left - 1e-4f && s.right <= t.right + 1e-4f && s.top >= t.top - 1e-4f && s.bottom <= t.bottom + 1e-4f)
    }

    @Test fun centredSubjectStaysCentredAndZooms() {
        val plan = Framing.plan(Framing.Box(0.45f, 0.45f, 0.55f, 0.55f), maxZoom = 10f)
        assertEquals(Framing.Rule.CENTRE, plan.rule)
        assertEquals(Framing.FILL / 0.1f, plan.zoom, 1e-3f)
        assertEquals(0.5f, plan.aimX, 1e-4f)
        // A little below the middle: room above the subject.
        val v = (0.5f - plan.target.top) / plan.target.height
        assertEquals(Framing.SUBJECT_Y, v, 1e-3f)
    }

    @Test fun offCentreSubjectGoesOnTheNearerThird() {
        val plan = Framing.plan(Framing.Box(0.15f, 0.4f, 0.25f, 0.5f), maxZoom = 2f)
        assertEquals(Framing.Rule.THIRDS, plan.rule)
        assertEquals(2f, plan.zoom, 1e-4f)
        val u = (0.2f - plan.target.left) / plan.target.width
        assertEquals(1f / 3, u, 1e-3f)
    }

    @Test fun zoomIsCappedAndSmallStepsAreDropped() {
        assertEquals(1.5f, Framing.plan(Framing.Box(0.48f, 0.48f, 0.52f, 0.52f), maxZoom = 1.5f).zoom, 1e-4f)
        // A subject already filling the frame: no zoom, and nothing worth moving.
        val big = Framing.plan(Framing.Box(0.2f, 0.25f, 0.8f, 0.8f), maxZoom = 4f)
        assertFalse(big.zooms)
        assertTrue(big.alreadyGood)
    }

    @Test fun touchOnAFlatAreaFramesAroundTheTouch() {
        val sal = Framing.saliency(listOf(Framing.grid(scene(0.75f, 0.3f), w, h)))
        val box = Framing.subjectAt(sal, 0.2f, 0.8f)
        assertTrue(0.2f in box.left..box.right && 0.8f in box.top..box.bottom)
        assertTrue(box.width < 0.6f)
    }

    @Test fun touchOnTheSubjectFramesIt() {
        val sal = Framing.saliency(listOf(Framing.grid(scene(0.7f, 0.35f), w, h)))
        val box = Framing.subjectAt(sal, 0.68f, 0.37f)
        assertTrue("$box", 0.7f in box.left..box.right && 0.35f in box.top..box.bottom)
    }

    @Test fun projectionFollowsTheTurn() {
        val aspect = 0.75f
        val f = Framing.focalWidths(24f, aspect)
        // A 24 mm lens sees about 57 degrees across a 3:4 portrait frame.
        assertEquals(57f, Math.toDegrees(2 * kotlin.math.atan(0.5 / f)).toFloat(), 1f)
        val (ax, ay) = Framing.angles(0.3f, 0.6f, f, aspect)
        val (x, y) = Framing.project(ax, ay, 0f, 0f, f, aspect)
        assertEquals(0.3f, x, 1e-4f)
        assertEquals(0.6f, y, 1e-4f)
        // Turning the phone left (positive yaw) brings a point on the left towards the centre.
        val (turned, _) = Framing.project(ax, ay, -ax, 0f, f, aspect)
        assertEquals(0.5f, turned, 1e-4f)
        assertTrue(Framing.project(ax, ay, 0.05f, 0f, f, aspect).first > x)
        // Tilting up moves the scene down.
        assertTrue(Framing.project(ax, ay, 0f, 0.05f, f, aspect).second > y)
        assertTrue(abs(Framing.project(0f, 0f, 0f, 0f, f, aspect).first - 0.5f) < 1e-6f)
    }
}
