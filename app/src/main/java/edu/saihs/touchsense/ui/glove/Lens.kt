package edu.saihs.touchsense.ui.glove

import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.fusion.Geometry
import edu.saihs.touchsense.scene.SceneFinder

/**
 * How the camera's own picture is drawn without its lens distortion: a grid of points and where each belongs, and
 * enlarged by [zoom], just enough that no empty edge is left. All positions are 0-1.
 */
class Lens(private val camera: FusionCalib.Camera) {
    val zoom: Float = if (!camera.distorted) 1f else (0..60).map { 1f + it * 0.005f }.firstOrNull(::fills) ?: 1.3f

    /** Where the ([COLUMNS] + 1) x ([ROWS] + 1) grid points of the camera's picture are drawn: x and y in turn, row by row. */
    val grid = FloatArray((COLUMNS + 1) * (ROWS + 1) * 2).also { g ->
        for (r in 0..ROWS) for (c in 0..COLUMNS) SceneFinder.straight(camera, c / COLUMNS.toFloat(), r / ROWS.toFloat()) { x, y ->
            val i = (r * (COLUMNS + 1) + c) * 2
            g[i] = place(x)
            g[i + 1] = place(y)
        }
    }

    /** From a position on the picture without distortion, as in a Scene, to where it is drawn. */
    fun place(v: Float) = (v - 0.5f) * zoom + 0.5f

    /** Whether every point on the edge of the view shows a part of the camera's picture. */
    private fun fills(zoom: Float): Boolean {
        val p = DoubleArray(2)
        fun shows(u: Float, v: Float): Boolean {
            val x = ((u - 0.5) / zoom + 0.5) * camera.width - 0.5
            val y = ((v - 0.5) / zoom + 0.5) * camera.height - 0.5
            Geometry.distort(camera.dist, (x - camera.cx) / camera.fx, (y - camera.cy) / camera.fy, p)
            return p[0] * camera.fx + camera.cx + 0.5 in 0.0..camera.width.toDouble() && p[1] * camera.fy + camera.cy + 0.5 in 0.0..camera.height.toDouble()
        }
        return (0..24).all { val s = it / 24f; shows(s, 0f) && shows(s, 1f) && shows(0f, s) && shows(1f, s) }
    }

    companion object {
        const val COLUMNS = 16
        const val ROWS = 12
    }
}
