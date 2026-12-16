package com.itszain.skydroid.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GridSpecTest {

    @Test
    fun `grid cell count matches dimensions`() {
        val grid = GridSpec.forScreen(1600, 2560, fastest = false)
        assertTrue(grid.cols in 4..12)
        assertTrue(grid.rows in 4..16)
        assertEquals(grid.cols * grid.rows, grid.cells.size)
    }

    @Test
    fun `fastest mode uses fewer cells than default`() {
        val fast = GridSpec.forScreen(1600, 2560, fastest = true)
        val normal = GridSpec.forScreen(1600, 2560, fastest = false)
        assertTrue(fast.cells.size < normal.cells.size)
    }

    @Test
    fun `cell ids are row underscore column`() {
        val grid = GridSpec(4, 4)
        assertNotNull(grid.cell("g0_0"))
        assertNotNull(grid.cell("g3_3"))
        assertNull(grid.cell("nope"))
        assertEquals("g1_2", grid.cell("g1_2")?.id)
    }

    @Test
    fun `normalized point for first cell center is inside first cell`() {
        val grid = GridSpec(4, 4)
        val (x, y) = grid.normalizedPoint("g0_0", "mc")!!
        assertTrue(x in 125f..250f)
        assertTrue(y in 125f..250f)
    }

    @Test
    fun `pixel rect stays on screen and zoom shrinks the region`() {
        val grid = GridSpec(4, 4)
        val w = 1080
        val h = 1920
        val whole = grid.pixelRect("g1_1", "mc", w, h)!!
        val topLeft = grid.pixelRect("g1_1", "tl", w, h)!!
        assertTrue(whole[0] >= 0 && whole[1] >= 0)
        assertTrue(whole[2] <= w && whole[3] <= h)
        assertTrue(whole[2] - whole[0] > topLeft[2] - topLeft[0])
        assertTrue(whole[3] - whole[1] > topLeft[3] - topLeft[1])
    }

    @Test
    fun `invalid zoom falls back to middle center`() {
        val grid = GridSpec(4, 4)
        assertEquals(
            grid.pixelRect("g2_2", "mc", 1000, 1000)!!.toList(),
            grid.pixelRect("g2_2", "bogus", 1000, 1000)!!.toList()
        )
    }

    @Test
    fun `zoom ids list contains nine subcells`() {
        assertEquals(9, GridSpec.ZOOM_IDS.size)
        assertTrue("mc" in GridSpec.ZOOM_IDS)
        assertTrue("br" in GridSpec.ZOOM_IDS)
    }
}
