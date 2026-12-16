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
        val cell = grid.cell("g1_1")!!
        val cellW = ((cell.x1 - cell.x0) / 1000f * w)
        val cellH = ((cell.y1 - cell.y0) / 1000f * h)
        val zoomed = grid.pixelRect("g1_1", "tl", w, h)!!
        val middle = grid.pixelRect("g1_1", "mc", w, h)!!
        assertTrue(zoomed[0] >= 0 && zoomed[1] >= 0)
        assertTrue(zoomed[2] <= w && zoomed[3] <= h)
        assertTrue(middle[0] >= zoomed[0] && middle[1] >= zoomed[1])
        assertTrue(middle[2] <= w && middle[3] <= h)
        // A zoomed subcell is roughly one third of the full grid cell.
        assertTrue(zoomed[2] - zoomed[0] < cellW * 0.5f)
        assertTrue(zoomed[3] - zoomed[1] < cellH * 0.5f)
        assertTrue(zoomed[2] - zoomed[0] > cellW * 0.2f)
        assertTrue(zoomed[3] - zoomed[1] > cellH * 0.2f)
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
