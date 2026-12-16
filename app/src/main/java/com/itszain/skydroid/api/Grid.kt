package com.itszain.skydroid.api

import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A row/column grid over the whole display in normalized 0..1000 coordinates. */
data class GridSpec(
    val cols: Int,
    val rows: Int
) {
    data class Cell(
        val id: String,
        val row: Int,
        val col: Int,
        val x0: Int,
        val y0: Int,
        val x1: Int,
        val y1: Int
    )

    val cells: List<Cell> by lazy {
        buildList {
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val x0 = (c * 1000.0 / cols).roundToInt()
                    val x1 = ((c + 1) * 1000.0 / cols).roundToInt()
                    val y0 = (r * 1000.0 / rows).roundToInt()
                    val y1 = ((r + 1) * 1000.0 / rows).roundToInt()
                    add(Cell("g${r}_${c}", r, c, x0, y0, x1, y1))
                }
            }
        }
    }

    fun cell(id: String?): Cell? = cells.firstOrNull { it.id == id }

    /** Normalized center of [cellId] refined by a 3x3 zoom key (tl, tc, tr, ml, mc, mr, bl, bc, br). */
    fun normalizedPoint(cellId: String?, zoom: String?): Pair<Float, Float>? {
        val cell = cell(cellId) ?: return null
        val sub = zoomSubcell(zoom)
        val w = cell.x1 - cell.x0
        val h = cell.y1 - cell.y0
        val nx = cell.x0 + (sub.first + 0.5f) / 3f * w
        val ny = cell.y0 + (sub.second + 0.5f) / 3f * h
        return nx.coerceIn(0f, 1000f) to ny.coerceIn(0f, 1000f)
    }

    /** Pixel rect of the effective region (the chosen cell or its 3x3 subcell). */
    fun pixelRect(cellId: String?, zoom: String?, screenW: Int, screenH: Int): IntArray? {
        val cell = cell(cellId) ?: return null
        val sub = zoomSubcell(zoom)
        val w = (cell.x1 - cell.x0) / 3f
        val h = (cell.y1 - cell.y0) / 3f
        val x0 = cell.x0 + sub.first * w
        val y0 = cell.y0 + sub.second * h
        return intArrayOf(
            (x0 / 1000f * screenW).roundToInt(),
            (y0 / 1000f * screenH).roundToInt(),
            ((x0 + w) / 1000f * screenW).roundToInt(),
            ((y0 + h) / 1000f * screenH).roundToInt()
        )
    }

    companion object {
        const val ZOOM_KEYS = "tl,tc,tr,ml,mc,mr,bl,bc,br"
        val ZOOM_IDS = listOf("tl", "tc", "tr", "ml", "mc", "mr", "bl", "bc", "br")

        private fun zoomSubcell(zoom: String?): Pair<Float, Float> = when (zoom) {
            "tl" -> 0f to 0f
            "tc" -> 1f to 0f
            "tr" -> 2f to 0f
            "ml" -> 0f to 1f
            "mc" -> 1f to 1f
            "mr" -> 2f to 1f
            "bl" -> 0f to 2f
            "bc" -> 1f to 2f
            "br" -> 2f to 2f
            else -> 1f to 1f
        }

        /**
         * Picks a column/row count so cells are close to square in physical pixels.
         * Fastest mode uses fewer, larger cells; default mode uses a denser grid.
         */
        fun forScreen(screenW: Int, screenH: Int, fastest: Boolean): GridSpec {
            val safeW = screenW.coerceAtLeast(1)
            val safeH = screenH.coerceAtLeast(1)
            val aspect = safeH.toFloat() / safeW.toFloat()
            val targetCells = if (fastest) 56.0 else 96.0
            val cols = sqrt(targetCells / aspect).roundToInt().coerceIn(4, 12)
            val rows = (targetCells / cols).roundToInt().coerceIn(4, 16)
            return GridSpec(cols, rows)
        }
    }
}
