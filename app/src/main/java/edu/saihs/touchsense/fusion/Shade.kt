package edu.saihs.touchsense.fusion

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * The full-resolution step of the fusion for one pixel, in plain Kotlin. The fragment shader of the fusion
 * view (ui/glove/FusionRenderer.kt) computes the same thing on the graphics chip; the unit tests run this
 * one against the PC version, so a change here has to be made in the shader too.
 *
 * Both maps are upsampled the same way (joint bilateral upsampling, sections 3.6 and 3.8 of ALGORITHM.md):
 * a pixel p takes the 3x3 low-resolution cells q around its own cell,
 *   weight = exp(−|p↓ − q|² / 2) · exp(−(I(p) − I↓(q))² / 2σI²)          I: blurred brightness
 * and for the temperature also · exp(−(code(p) − code↓(q))² / 2σD²), the depth codes, so that color does
 * not cross a depth edge. Cells outside the picture count nothing.
 */
class FusionShade(private val f: FusionFrame) {
    private val t = f.tables

    /** Depth, temperature and visibility of one pixel. */
    class Pixel {
        /** 1/Z in 1/mm; 0 = unknown. */
        var inv = 0f
        /** °C; NaN = unknown, or [hidden]. */
        var temp = Float.NaN
        /** The camera sees this point but the thermal camera does not: something nearer is in its way. */
        var hidden = false
    }

    internal val lutLum get() = t.lutLum
    internal val lutDepth get() = t.lutDepth

    /** 1/Z at pixel ([x], [y]): Σ w · c · 1/Z ÷ Σ w · c over the 3x3 cells, c = confidence. */
    fun inverseDepth(x: Int, y: Int): Float {
        val g = f.guide[y * f.width + x].toInt() and 0xFF
        var num = 0f
        var den = 0f
        for (dy in -1..1) {
            val qy = t.iy[y] + dy
            if (qy < 0 || qy >= f.lowH) continue
            for (dx in -1..1) {
                val qx = t.ix[x] + dx
                if (qx < 0 || qx >= f.lowW) continue
                val q = (qy * f.lowW + qx) * 4
                val w = (t.wy[y * 3 + dy + 1] * t.wx[x * 3 + dx + 1]).toFloat() * t.lutLum[abs(g - f.depthLow[q + 2].toInt())]
                num += w * f.depthLow[q]
                den += w * f.depthLow[q + 1]
            }
        }
        return if (den > 1e-6f) num / den else 0f
    }

    /** Fills [out] for pixel ([x], [y]). A pixel is hidden when more than half of the weight around it is. */
    fun pixel(x: Int, y: Int, out: Pixel) {
        out.inv = inverseDepth(x, y)
        out.temp = Float.NaN
        out.hidden = false
        if (!f.hasThermal) return
        val g = f.guide[y * f.width + x].toInt() and 0xFF
        val code = ThermalMap.depthCode(out.inv)
        var sumT = 0f
        var sumC = 0f
        var sumHidden = 0f
        var sumAll = 0f
        for (dy in -1..1) {
            val qy = t.iy[y] + dy
            if (qy < 0 || qy >= f.lowH) continue
            for (dx in -1..1) {
                val qx = t.ix[x] + dx
                if (qx < 0 || qx >= f.lowW) continue
                val q = (qy * f.lowW + qx) * 4
                val w = (t.wy[y * 3 + dy + 1] * t.wx[x * 3 + dx + 1]).toFloat() * t.lutLum[abs(g - f.depthLow[q + 2].toInt())] *
                    t.lutDepth[abs(code - f.depthLow[q + 3].toInt())]
                sumT += w * f.thermalLow[q]
                sumC += w * f.thermalLow[q + 1]
                sumHidden += w * f.thermalLow[q + 2]
                sumAll += w
            }
        }
        out.hidden = sumHidden > 0.5f * sumAll
        if (sumC > 1e-6f && !out.hidden) out.temp = sumT / sumC
    }

    /** The color (0xRRGGBB) of pixel ([x], [y]) whose camera color is [rgb]; [p] comes from [pixel]. */
    fun color(mode: FusionMode, x: Int, y: Int, rgb: Int, p: Pixel): Int {
        if (mode == FusionMode.RGB || (mode != FusionMode.DEPTH && !f.hasThermal)) return rgb and 0xFFFFFF
        val grey = ((rgb shr 16 and 0xFF) * 9798 + (rgb shr 8 and 0xFF) * 19235 + (rgb and 0xFF) * 3735 + 16384) shr 15
        if (mode == FusionMode.DEPTH) {
            if (p.inv <= 1e-8f) return triple((grey * 0.5).toInt())                    // no distance: the dark camera picture
            val c = Palettes.turbo[255 - ThermalMap.depthCode(p.inv, DEPTH_NEAR_MM, DEPTH_FAR_MM)]
            val borrowed = f.thermalLow[(t.iy[y] * f.lowW + t.ix[x]) * 4 + 3] > 0
            return if (borrowed) mix(c) { it * 0.55 + grey * 0.45 } else c
        }
        val o = f.options
        // Unknown temperatures take the low end, as the PC version does; they get no color in the overlay anyway.
        val lo = f.paletteLoC.toFloat()
        val index = ((if (p.temp.isNaN()) lo else p.temp) - lo) * (255.0 / (f.paletteHiC - f.paletteLoC)).toFloat()
        val c = Palettes.iron[if (index <= 0) 0 else if (index >= 255) 255 else index.toInt()]
        if (mode == FusionMode.OVERLAY) {
            if (p.temp.isNaN()) return rgb and 0xFFFFFF
            val a = ((abs(p.temp - f.ambientC) - o.alphaLoC.toFloat()) / (o.alphaHiC - o.alphaLoC).toFloat()).coerceIn(0f, 1f) * (o.alphaMax * f.fade).toFloat()
            val keep = 1f - a
            return blend(rgb, c) { camera, heat -> Math.rint(((camera * keep + heat * a) / (keep + a + 1e-5f)).toDouble()).toInt() }
        }
        // THERMAL: unknown temperatures show the dark camera picture; the camera's edges are drawn in white.
        val shown = if (p.temp.isNaN()) triple((grey * 0.4).toInt()) else c
        return if (edge(x, y)) mix(shown) { it * 0.3 + 255 * 0.7 } else shown
    }

    /** An edge of the camera picture: the Sobel gradient of the blurred brightness is strong. */
    fun edge(x: Int, y: Int): Boolean {
        fun g(dx: Int, dy: Int) = f.guide[(y + dy).coerceIn(0, f.height - 1) * f.width + (x + dx).coerceIn(0, f.width - 1)].toInt() and 0xFF
        val gx = g(1, -1) + 2 * g(1, 0) + g(1, 1) - g(-1, -1) - 2 * g(-1, 0) - g(-1, 1)
        val gy = g(-1, 1) + 2 * g(0, 1) + g(1, 1) - g(-1, -1) - 2 * g(0, -1) - g(1, -1)
        return abs(gx) + abs(gy) >= EDGE
    }

    private fun triple(v: Int) = (v shl 16) or (v shl 8) or v

    private inline fun mix(c: Int, channel: (Int) -> Double) =
        (channel(c shr 16 and 0xFF).toInt() shl 16) or (channel(c shr 8 and 0xFF).toInt() shl 8) or channel(c and 0xFF).toInt()

    private inline fun blend(a: Int, b: Int, channel: (Int, Int) -> Int) =
        (channel(a shr 16 and 0xFF, b shr 16 and 0xFF) shl 16) or (channel(a shr 8 and 0xFF, b shr 8 and 0xFF) shl 8) or channel(a and 0xFF, b and 0xFF)

    /** What does not change from picture to picture: which cell a pixel belongs to, and the weights. */
    internal class Tables(width: Int, height: Int, lowW: Int, lowH: Int, options: FusionOptions) {
        /** The low-resolution cell of every column and row. */
        val ix = IntArray(width) { min(it * lowW / width, lowW - 1) }
        val iy = IntArray(height) { min(it * lowH / height, lowH - 1) }
        /** Position weights of the three cells around it, per column and per row: exp(−d² / 2), d in cells. */
        val wx = DoubleArray(width * 3) { near((it / 3 + 0.5) * lowW / width - 0.5 - (ix[it / 3] + it % 3 - 1)) }
        val wy = DoubleArray(height * 3) { near((it / 3 + 0.5) * lowH / height - 0.5 - (iy[it / 3] + it % 3 - 1)) }
        val lutLum = Fusion.rangeTable(options.sigmaLum)
        val lutDepth = Fusion.rangeTable(options.sigmaDepth / (kotlin.math.ln(6000.0 / 30.0) / 255.0))

        private fun near(d: Double) = exp(-(d * d) / 2)
    }

    companion object {
        /** The ends of the distance scale in mm. */
        const val DEPTH_NEAR_MM = 80f
        const val DEPTH_FAR_MM = 4000f
        /** Sum of the two Sobel gradients (1 2 1 weights, grey levels) from which a pixel counts as an edge. */
        const val EDGE = 100
    }
}
