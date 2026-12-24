package edu.saihs.touchsense.scene

import edu.saihs.touchsense.fusion.FusionFrame
import edu.saihs.touchsense.fusion.FusionShade
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.vision.Box
import kotlin.math.max
import kotlin.math.min

/** The glove's temperature levels in °C: dangerous from [cautionC] up and from [coldC] down. */
class HeatLevels(val cautionC: Float, val warningC: Float, val criticalC: Float, val coldC: Float) {
    fun of(c: Float): Severity? = when {
        c >= criticalC -> Severity.CRITICAL
        c >= warningC -> Severity.WARNING
        c >= cautionC -> Severity.CAUTION
        c <= coldC -> Severity.COLD
        else -> null
    }
}

/** For sorting: heat before cold, as on the home page, and the hotter level first. */
internal val Severity.rank get() = if (isHeat) code + 1 else 0

/**
 * Where the temperature of the fused picture reaches the glove's levels, at half the picture's size. The temperatures
 * are the upsampled ones ([FusionShade], joint bilateral upsampling), so the outlines follow the edges the camera
 * sees and not the 32x24 thermal pixels.
 */
class HeatMap private constructor(
    val width: Int, val height: Int,
    /** Per pixel, row by row: 0 = harmless, else 1 + [Severity.code]. */
    val levels: ByteArray,
    /** Which of [marks] a pixel belongs to: 0 = none, else 1 + its index. */
    private val region: IntArray,
    /** The most dangerous first. */
    val marks: List<HeatMark>,
) {
    /** The share of mark [i] that lies in [box], and the share of [box] that it covers. */
    fun overlap(i: Int, box: Box): Pair<Float, Float> {
        val b = marks[i].box
        var all = 0
        var both = 0
        for (y in rows(b, height)) for (x in columns(b, width)) if (region[y * width + x] == i + 1) {
            all++
            if ((x + 0.5f) / width in box.left..box.right && (y + 0.5f) / height in box.top..box.bottom) both++
        }
        val area = (box.right - box.left) * width * (box.bottom - box.top) * height
        return (if (all == 0) 0f else both.toFloat() / all) to (if (area <= 0) 0f else both / area)
    }

    /** Connected pixels beyond a level; later also several such places that count as one. */
    private class Region(val hot: Boolean) {
        var peak = if (hot) Float.NEGATIVE_INFINITY else Float.POSITIVE_INFINITY
        var pixels = 0
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1
        val outline = Lines()

        fun near(r: Region) = max(left - r.right, r.left - right) <= NEAR && max(top - r.bottom, r.top - bottom) <= NEAR

        fun add(r: Region) {
            peak = if (hot) max(peak, r.peak) else min(peak, r.peak)
            pixels += r.pixels
            left = min(left, r.left); right = max(right, r.right)
            top = min(top, r.top); bottom = max(bottom, r.bottom)
        }
    }

    /** A growing list of numbers. */
    private class Lines {
        private var data = FloatArray(256)
        private var size = 0
        fun add(x0: Float, y0: Float, x1: Float, y1: Float) {
            if (size + 4 > data.size) data = data.copyOf(data.size * 2)
            data[size++] = x0; data[size++] = y0; data[size++] = x1; data[size++] = y1
        }
        fun toArray() = data.copyOf(size)
    }

    companion object {
        /** One value for every second row and column of the picture. */
        private const val STEP = 2
        /*
         * One thermal pixel covers about 14x15 of these pixels. Whatever is smaller comes from the upsampling and not
         * from the thermal camera, so the outlines are smoothed that far, small holes are closed and small spots dropped.
         */
        private const val MIN_PIXELS = 60
        private const val MAX_HOLE = 400
        /** Places at most this far apart count as one. */
        private const val NEAR = 14
        /** Radius of the box the outlines are smoothed with, twice. */
        private const val SMOOTH = 4
        private const val HALF = 0.5f

        fun of(f: FusionFrame, l: HeatLevels): HeatMap {
            val w = f.width / STEP
            val h = f.height / STEP
            val temp = FloatArray(w * h) { (l.cautionC + l.coldC) / 2 }     // harmless
            if (f.hasThermal && f.fade > 0) upsample(f, l, temp, w)
            return of(temp, w, h, l)
        }

        /** [temp]: °C of each pixel, row by row. */
        internal fun of(temp: FloatArray, w: Int, h: Int, l: HeatLevels): HeatMap {
            val hot = area(temp, w, h) { it >= l.cautionC }
            val cold = area(temp, w, h) { it <= l.coldC }

            // Connected pixels beyond a level are one place. Tiny ones are dropped.
            val region = IntArray(w * h)
            val queue = IntArray(w * h)
            val found = ArrayList<Region>()
            for ((area, isHot) in listOf(hot to true, cold to false)) if (area != null) for (start in temp.indices) {
                if (region[start] != 0 || area[start] < HALF) continue
                val r = Region(isHot)
                var end = 0
                fun visit(i: Int) {
                    if (region[i] != 0 || area[i] < HALF) return
                    region[i] = found.size + 1
                    queue[end++] = i
                }
                visit(start)
                var at = 0
                while (at < end) {
                    val i = queue[at++]
                    val x = i % w
                    val y = i / w
                    r.peak = if (isHot) max(r.peak, temp[i]) else min(r.peak, temp[i])
                    r.left = min(r.left, x); r.right = max(r.right, x)
                    r.top = min(r.top, y); r.bottom = max(r.bottom, y)
                    if (x > 0) visit(i - 1)
                    if (x < w - 1) visit(i + 1)
                    if (y > 0) visit(i - w)
                    if (y < h - 1) visit(i + w)
                }
                r.pixels = end
                if (end >= MIN_PIXELS) found += r else for (k in 0 until end) { area[queue[k]] = 0f; region[queue[k]] = 0 }
            }

            // The thermal camera can't tell places apart that lie this close together.
            val whole = IntArray(found.size) { it }
            for (i in found.indices) for (j in 0 until i) if (whole[i] != whole[j] && found[i].hot == found[j].hot && found[i].near(found[j])) {
                val from = whole[i]
                for (k in whole.indices) if (whole[k] == from) whole[k] = whole[j]
            }
            val merged = whole.distinct().associateWith { w0 -> found[w0].also { r -> found.indices.filter { it != w0 && whole[it] == w0 }.forEach { r.add(found[it]) } } }

            // The most dangerous first; the pixels then refer to that order.
            fun severity(r: Region) = l.of(r.peak) ?: if (r.hot) Severity.CAUTION else Severity.COLD
            val order = merged.keys.sortedWith(compareByDescending<Int> { severity(merged.getValue(it)).rank }.thenByDescending { merged.getValue(it).pixels })
            val place = IntArray(found.size + 1)
            found.indices.forEach { place[it + 1] = order.indexOf(whole[it]) + 1 }
            for (i in region.indices) region[i] = place[region[i]]
            val sorted = order.map(merged::getValue)
            for (area in listOfNotNull(hot, cold)) trace(area, w, h, region, sorted)

            val levels = ByteArray(w * h)
            val warning = area(temp, w, h) { it >= l.warningC }
            val critical = area(temp, w, h) { it >= l.criticalC }
            for (i in levels.indices) {
                val r = sorted.getOrNull(region[i] - 1) ?: continue
                val level = when {
                    !r.hot -> Severity.COLD
                    critical != null && critical[i] >= HALF -> Severity.CRITICAL
                    warning != null && warning[i] >= HALF -> Severity.WARNING
                    else -> Severity.CAUTION
                }
                levels[i] = (1 + level.code).toByte()
            }
            return HeatMap(w, h, levels, region, sorted.map {
                HeatMark(severity(it), it.peak, Box(it.left / w.toFloat(), it.top / h.toFloat(), (it.right + 1f) / w, (it.bottom + 1f) / h), it.outline.toArray())
            })
        }

        /**
         * The pixels that are [inside], as an area with smooth edges: each pixel gets the share of its surroundings that
         * is inside, and from [HALF] on it belongs to the area. Null when there are none.
         */
        private inline fun area(temp: FloatArray, w: Int, h: Int, inside: (Float) -> Boolean): FloatArray? {
            val a = FloatArray(temp.size)
            var any = false
            for (i in temp.indices) if (inside(temp[i])) { a[i] = 1f; any = true }
            if (!any) return null
            closeHoles(a, w, h)
            repeat(2) { blur(a, w, h) }
            return a
        }

        /** Fills what is not inside but surrounded by it, up to [MAX_HOLE] pixels. */
        private fun closeHoles(a: FloatArray, w: Int, h: Int) {
            val seen = BooleanArray(a.size) { a[it] != 0f }
            val queue = IntArray(a.size)
            for (start in a.indices) {
                if (seen[start]) continue
                var end = 0
                fun visit(i: Int) { if (!seen[i]) { seen[i] = true; queue[end++] = i } }
                visit(start)
                var at = 0
                var open = false
                while (at < end) {
                    val i = queue[at++]
                    val x = i % w
                    val y = i / w
                    if (x == 0 || y == 0 || x == w - 1 || y == h - 1) open = true
                    if (x > 0) visit(i - 1)
                    if (x < w - 1) visit(i + 1)
                    if (y > 0) visit(i - w)
                    if (y < h - 1) visit(i + w)
                }
                if (!open && end <= MAX_HOLE) for (k in 0 until end) a[queue[k]] = 1f
            }
        }

        /** Every pixel becomes the average of the box around it; beyond the picture's edge it goes on like at the edge. */
        private fun blur(a: FloatArray, w: Int, h: Int) {
            val line = FloatArray(max(w, h))
            fun along(start: Int, step: Int, n: Int) {
                for (k in 0 until n) line[k] = a[start + k * step]
                var sum = 0f
                for (k in -SMOOTH..SMOOTH) sum += line[k.coerceIn(0, n - 1)]
                for (k in 0 until n) {
                    a[start + k * step] = sum / (2 * SMOOTH + 1)
                    sum += line[min(n - 1, k + SMOOTH + 1)] - line[max(0, k - SMOOTH)]
                }
            }
            for (y in 0 until h) along(y * w, 1, w)
            for (x in 0 until w) along(x, w, h)
        }

        /** A pixel's temperature is an average of the 3x3 cells around it: where none of them reaches a level, it can't either. */
        private fun upsample(f: FusionFrame, l: HeatLevels, temp: FloatArray, w: Int) {
            val shade = FusionShade(f)
            val p = FusionShade.Pixel()
            val block = f.width / f.lowW / STEP
            for (cy in 0 until f.lowH) for (cx in 0 until f.lowW) {
                if (!reaches(f, cx, cy, l)) continue
                for (y in cy * block until (cy + 1) * block) for (x in cx * block until (cx + 1) * block) {
                    shade.pixel(x * STEP + 1, y * STEP + 1, p)
                    if (!p.temp.isNaN()) temp[y * w + x] = p.temp
                }
            }
        }

        private fun reaches(f: FusionFrame, cx: Int, cy: Int, l: HeatLevels): Boolean {
            for (qy in max(0, cy - 1)..min(f.lowH - 1, cy + 1)) for (qx in max(0, cx - 1)..min(f.lowW - 1, cx + 1)) {
                val q = (qy * f.lowW + qx) * 4
                val weight = f.thermalLow[q + 1]
                if (weight > 0) (f.thermalLow[q] / weight).let { if (it >= l.cautionC || it <= l.coldC) return true }
            }
            return false
        }

        /**
         * The edge of an [area] as one or two short pieces per 2x2 pixels (marching squares), given to the region they
         * enclose.
         */
        private fun trace(area: FloatArray, w: Int, h: Int, region: IntArray, regions: List<Region>) {
            for (y in 0 until h - 1) for (x in 0 until w - 1) {
                val i = y * w + x
                val a = area[i] - HALF
                val b = area[i + 1] - HALF
                val c = area[i + w + 1] - HALF
                val d = area[i + w] - HALF
                val inside = (if (a >= 0) 1 else 0) or (if (b >= 0) 2 else 0) or (if (c >= 0) 4 else 0) or (if (d >= 0) 8 else 0)
                if (inside == 0 || inside == 15) continue
                val owner = region[if (a >= 0) i else if (b >= 0) i + 1 else if (c >= 0) i + w + 1 else i + w]
                if (owner == 0) continue
                val out = regions[owner - 1].outline
                // Where the line crosses the four sides, in pixels; the middle of pixel 0 is at 0.5.
                val left = x + 0.5f
                val top = y + 0.5f
                val tx = (left + a / (a - b)) / w
                val bx = (left + d / (d - c)) / w
                val ly = (top + a / (a - d)) / h
                val ry = (top + b / (b - c)) / h
                val x0 = left / w
                val x1 = (left + 1) / w
                val y0 = top / h
                val y1 = (top + 1) / h
                when (inside) {
                    1, 14 -> out.add(x0, ly, tx, y0)
                    2, 13 -> out.add(tx, y0, x1, ry)
                    4, 11 -> out.add(x1, ry, bx, y1)
                    8, 7 -> out.add(bx, y1, x0, ly)
                    3, 12 -> out.add(x0, ly, x1, ry)
                    6, 9 -> out.add(tx, y0, bx, y1)
                    5 -> { out.add(x0, ly, tx, y0); out.add(x1, ry, bx, y1) }
                    10 -> { out.add(tx, y0, x1, ry); out.add(bx, y1, x0, ly) }
                }
            }
        }

        private fun columns(b: Box, w: Int) = (b.left * w).toInt() until min(w, (b.right * w + 0.5f).toInt())
        private fun rows(b: Box, h: Int) = (b.top * h).toInt() until min(h, (b.bottom * h + 0.5f).toInt())
    }
}
