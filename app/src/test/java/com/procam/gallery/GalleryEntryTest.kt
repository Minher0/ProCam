package com.procam.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryEntryTest {
    private fun item(key: Long, name: String, t: Long) = GalleryItem(key = key, name = name, jpeg = null, raw = null, dateTaken = t)

    @Test fun burstFramesShareTheirBurstName() {
        assertEquals("PRC_20261219_221000_123", item(1, "PRC_20261219_221000_123_BURST007", 0).burst)
        assertNull(item(1, "PRC_20261219_221000_123", 0).burst)
    }

    @Test fun aBurstBecomesOneEntryInShootingOrderAtItsNewestPlace() {
        // Newest first, as the repository lists them.
        val items = listOf(
            item(1, "PRC_c", 500),
            item(4, "PRC_b_BURST003", 400),
            item(3, "PRC_b_BURST002", 390),
            item(2, "PRC_b_BURST001", 380),
            item(5, "PRC_a", 100),
        )
        val entries = GalleryEntry.group(items)
        assertEquals(3, entries.size)
        assertEquals(listOf(1L), entries[0].items.map { it.key })
        assertTrue(entries[1].isBurst)
        assertEquals(listOf(2L, 3L, 4L), entries[1].items.map { it.key })
        assertEquals(2L, entries[1].key)
        assertEquals(400L, entries[1].dateTaken)
        assertFalse(entries[2].isBurst)
    }

    @Test fun aBurstDownToOneFrameIsAPhoto() {
        val entries = GalleryEntry.group(listOf(item(9, "PRC_x_BURST004", 1)))
        assertEquals(1, entries.size)
        assertFalse(entries[0].isBurst)
    }
}
