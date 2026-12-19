package com.procam.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BurstAssemblerTest {
    private val out = mutableListOf<BurstAssembler.Part<String>>()
    private fun done() = out.filterIsInstance<BurstAssembler.Part.Done<String>>()
    private fun raw() = RawCopy(2, 1, ByteBuffer.allocateDirect(4).order(ByteOrder.LITTLE_ENDIAN))

    @Test fun framesInFlightArriveInAnyOrderAndAreMatchedByTimestamp() {
        val a = BurstAssembler<String>(wantJpeg = true, wantRaw = true) { out += it }
        // Three frames in flight; their parts interleave.
        a.started(1, 100); a.started(2, 200); a.started(3, 300)
        a.jpeg(200, byteArrayOf(2))
        a.result(1, 100, "r1")
        a.raw(300, raw())
        a.jpeg(100, byteArrayOf(1))
        assertTrue(out.isEmpty()) // frame 1 still lacks its RAW
        a.raw(100, raw())
        a.result(3, 300, "r3")
        a.jpeg(300, byteArrayOf(3))
        a.raw(200, raw())
        a.result(2, null, "r2") // no timestamp in the result: found by frame number
        assertEquals(listOf("r1", "r3", "r2"), done().map { it.result })
        assertArrayEquals(byteArrayOf(2), done()[2].jpeg)
        assertEquals(listOf(100L, 300L, 200L), done().map { it.timestamp })
    }

    @Test fun aLostBufferStillLetsTheFrameOutWithWhatCame() {
        val a = BurstAssembler<String>(wantJpeg = true, wantRaw = true) { out += it }
        a.started(7, 700)
        a.jpeg(700, byteArrayOf(7))
        a.result(7, 700, "r7")
        assertTrue(out.isEmpty())
        a.lost(7, raw = true)
        assertEquals(1, done().size)
        assertNull(done()[0].raw)
    }

    @Test fun aFailedFrameIsAMissAndNothingLostIsAMiss() {
        val a = BurstAssembler<String>(wantJpeg = true, wantRaw = false) { out += it }
        a.started(1, 10)
        a.failed(1)
        a.started(2, 20)
        a.result(2, 20, "r2")
        a.lost(2, raw = false)
        assertEquals(2, out.size)
        assertTrue(out.all { it === BurstAssembler.Part.Miss })
    }

    @Test fun jpegOnlyFramesDoNotWaitForARaw() {
        val a = BurstAssembler<String>(wantJpeg = true, wantRaw = false) { out += it }
        a.result(1, 10, "r")
        a.jpeg(10, byteArrayOf(1))
        assertEquals(1, done().size)
    }

    @Test fun rawCopyWritesItsSamplesAndTheirMaximum() {
        val b = ByteBuffer.allocateDirect(8).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(5).putShort(1023).putShort(0).putShort(64).rewind()
        val sink = ByteArrayOutputStream()
        assertEquals(1023, RawCopy(2, 2, b).writePixels(sink))
        assertEquals(8, sink.size())
        assertEquals(5, sink.toByteArray()[0].toInt())
    }
}
