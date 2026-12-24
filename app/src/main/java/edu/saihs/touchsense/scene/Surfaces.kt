package edu.saihs.touchsense.scene

import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.fusion.FusionFrame
import edu.saihs.touchsense.vision.Box
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Finds objects in the low-resolution depth map (80x60 cells). A table top or a wall is often nearer than the object
 * on it or in front of it, so large flat surfaces are taken out first; what is left in front of them are objects.
 */
internal class Depths(f: FusionFrame, camera: FusionCalib.Camera) {
    val width = f.lowW
    val height = f.lowH
    /** Distance of every cell in mm; 0 where the distance sensor does not reach. */
    val mm = FloatArray(width * height) { i ->
        val borrowed = f.thermalLow[i * 4 + 3] > 0      // guessed from neighbours outside the sensor's view
        if (borrowed || f.depthLow[i * 4 + 1] <= 0 || f.depthLow[i * 4] <= 0) 0f else f.depthLow[i * 4 + 1] / f.depthLow[i * 4]
    }
    /** The nearest reading of all; null without distances. The glove's vibration points there. */
    val nearestMm: Int? = mm.filter { it > 0 }.minOrNull()?.toInt()

    /** Focal lengths and centre of the camera in cells. */
    private val camera = camera.intrinsics(width, height).map { it.toFloat() }
    /** The rectangle the sensor sees: left, top, right, bottom (the last ones included). */
    private val seen = sides { mm[it] > 0 }
    /** Cells from one of the 8x8 distance zones to the next. */
    private val zone = max(1, (seen[2] - seen[0]) / 8)
    /** Cells of a table, a floor or a wall, and what lies behind them. */
    internal val background = BooleanArray(mm.size)
    /** The sides of the picture from which a table or a floor has been taken out. */
    private val tables = BooleanArray(4)

    init {
        // From the back to the front: the wall or the floor, then the table before it.
        f.points?.let { p ->
            val taken = BooleanArray(p.size / 3)
            var planes = 0
            while (planes < 3 && takeOutPlane(p, taken)) planes++
        }
    }

    /** How far away the object in [box] is: the nearer part of its middle, without the background if there is anything else. */
    fun of(box: Box): Int? {
        val mx = (box.right - box.left) * RIM
        val my = (box.bottom - box.top) * RIM
        val front = ArrayList<Float>()
        val all = ArrayList<Float>()
        for (y in span(box.top + my, box.bottom - my, height)) for (x in span(box.left + mx, box.right - mx, width)) {
            val i = y * width + x
            if (mm[i] > 0) { all += mm[i]; if (!background[i]) front += mm[i] }
        }
        val z = if (front.size >= MIN_CELLS / 2) front else all
        return if (z.size < MIN_CELLS / 2) null else z.sorted()[z.size / 4].toInt()
    }

    /** What stands in front of the background within [reachMm], the nearest first. */
    fun surfaces(reachMm: Int): List<Surface> {
        val left = BooleanArray(mm.size) { mm[it] > 0 && !background[it] }
        val order = mm.indices.filter { left[it] && mm[it] <= reachMm }.sortedBy { mm[it] }
        val queue = IntArray(mm.size)
        val out = ArrayList<Surface>()
        for (first in order) {
            if (!left[first]) continue
            // The connected cells at about the depth of the nearest one.
            val limit = max(mm[first] * SAME, mm[first] + SAME_MM)
            val cells = BooleanArray(mm.size)
            var end = 0
            fun visit(i: Int) { if (left[i] && mm[i] <= limit) { left[i] = false; cells[i] = true; queue[end++] = i } }
            visit(first)
            var at = 0
            while (at < end) {
                val i = queue[at++]
                val x = i % width
                if (x > 0) visit(i - 1)
                if (x < width - 1) visit(i + 1)
                if (i >= width) visit(i - width)
                if (i < mm.size - width) visit(i + width)
            }
            if (end < MIN_CELLS) continue
            val z = FloatArray(end) { mm[queue[it]] }.apply { sort() }[end / 10]
            val (x0, y0, x1, y1) = sides { cells[it] }
            // Smaller things are leftovers: glare from the sensor's window, steps in the depth map.
            if ((min(x1 - x0, y1 - y0) + 1) * z / camera[0] < SMALLEST_MM) continue
            // A wall that is not flat enough for takeOutPlane still reaches three sides of what the sensor sees, or fills most of it.
            val touching = listOf(x0 - seen[0], y0 - seen[1], seen[2] - x1, seen[3] - y1).count { it < zone }
            if (touching >= 3 || end > FILLS * mm.count { it > 0 } || !standsOut(cells)) continue
            out += Surface(this, cells, end, z.toInt(), Box(x0 / width.toFloat(), y0 / height.toFloat(), (x1 + 1f) / width, (y1 + 1f) / height))
        }
        return out.sortedBy { it.mm }
    }

    /**
     * Whether most of the outline has something clearly farther away behind it. Part of a table runs on instead. The map
     * is interpolated between the distance zones, so the step at an edge can take as long as one zone.
     */
    private fun standsOut(cells: BooleanArray): Boolean {
        var farther = 0
        var level = 0
        for (i in cells.indices) {
            if (!cells[i]) continue
            for ((dx, dy) in SIDES) {
                var x = i % width + dx
                var y = i / width + dy
                fun at() = if (x in 0 until width && y in 0 until height) mm[y * width + x] else 0f
                if (at() <= 0 || cells[y * width + x]) continue
                var steps = 1
                while (steps < zone && at() > 0 && at() <= mm[i] * STEP) { x += dx; y += dy; steps++ }
                if (at() > mm[i] * STEP) farther++ else level++
            }
        }
        return farther >= level
    }

    /**
     * Marks the largest flat surface that can be background; false when there is none. It is looked for in the 64
     * readings themselves: three of them give a plane, and the readings that fit it are counted (RANSAC).
     */
    private fun takeOutPlane(points: FloatArray, taken: BooleanArray): Boolean {
        val free = taken.indices.filter { points[it * 3 + 2] > 0 && !taken[it] }
        if (free.size < MIN_ZONES) return false
        val random = Random(7)      // the same picture always gives the same result
        var best: FloatArray? = null
        var most = 0
        repeat(TRIES) {
            val plane = plane(points, free[random.nextInt(free.size)], free[random.nextInt(free.size)], free[random.nextInt(free.size)]) ?: return@repeat
            val count = support(plane, points, taken)
            if (count > most) { most = count; best = plane }
        }
        val n = best ?: return false
        val flat = flat(n)
        if (low(n)) tables[side(n)] = true
        for (i in taken.indices) if (points[i * 3 + 2] > 0 && on(n, points, i) in 1 - flat..BEHIND) taken[i] = true
        val a = n[0] / camera[0]
        val b = n[1] / camera[1]
        val c = n[2] - a * camera[2] - b * camera[3]
        // Between two zones the map still shows the distance of one of them, so what is half a zone away on the plane counts too.
        val half = (abs(a) + abs(b)) * zone / 2
        for (i in mm.indices) if (mm[i] > 0 && (a * (i % width) + b * (i / width) + c) * mm[i] in 1 - flat - half * mm[i]..BEHIND) background[i] = true
        return true
    }

    /** The plane n through three points, n · P = 1; null when they lie too close to one line. */
    private fun plane(p: FloatArray, i: Int, j: Int, k: Int): FloatArray? {
        if (abs((j % 8 - i % 8) * (k / 8 - i / 8) - (k % 8 - i % 8) * (j / 8 - i / 8)) < 2) return null
        fun cross(a: Int, b: Int, x: Int) = p[a * 3 + (x + 1) % 3] * p[b * 3 + (x + 2) % 3] - p[a * 3 + (x + 2) % 3] * p[b * 3 + (x + 1) % 3]
        val n = FloatArray(3) { cross(i, j, it) + cross(j, k, it) + cross(k, i, it) }
        val size = (0..2).sumOf { (n[it] * p[i * 3 + it]).toDouble() }.toFloat()
        return if (abs(size) < 1) null else FloatArray(3) { n[it] / size }
    }

    /** 1 = point [i] lies on the plane, less = in front of it, more = behind it. */
    private fun on(n: FloatArray, p: FloatArray, i: Int) = n[0] * p[i * 3] + n[1] * p[i * 3 + 1] + n[2] * p[i * 3 + 2]

    /** More than 65 degrees away from facing the camera: a table seen at a low angle. At steeper angles it fills the view. */
    private fun low(n: FloatArray) = hypot(n[0], n[1]) > 2.1f * n[2]

    /** The side of the picture where the plane comes towards the hand: left, top, right, bottom. */
    private fun side(n: FloatArray) = if (abs(n[1]) >= abs(n[0])) { if (n[1] > 0) 3 else 1 } else { if (n[0] > 0) 2 else 0 }

    /** How far off the plane still counts as on it: 9 % of the distance, and not less than 8 mm. */
    private fun flat(n: FloatArray) = max(FLAT, FLAT_MM * sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2])).coerceAtMost(0.25f)

    /**
     * How many readings fit the plane; 0 when it can't be background. Nothing is visible behind a wall or below a table,
     * so a plane with readings behind it is the front of an object, or a mix of an object and what is around it.
     */
    private fun support(n: FloatArray, points: FloatArray, taken: BooleanArray): Int {
        val low = low(n)
        val side = side(n)
        // There is one table. A second one at the same side is the front of an object with a bit of what is around it.
        if (low && tables[side]) return 0
        val flat = flat(n)
        var all = 0
        var count = 0
        var behind = 0
        var behindThere = 0
        val fits = IntArray(4)
        val total = IntArray(4)
        for (i in taken.indices) {
            if (points[i * 3 + 2] <= 0) continue
            all++
            val ratio = on(n, points, i)
            val fit = !taken[i] && abs(ratio - 1) <= flat
            val beyond = !taken[i] && ratio > 1 + max(0.2f, flat)
            if (fit) count++ else if (beyond) behind++
            for (k in 0 until 4) {
                val rim = when (k) { 0 -> i % 8; 1 -> i / 8; 2 -> 7 - i % 8; else -> 7 - i / 8 }
                if (rim > if (low) 1 else 0) continue
                total[k]++
                if (fit) fits[k]++ else if (beyond && k == side) behindThere++
            }
        }
        if (count < MIN_ZONES || behind > all * 0.08f) return 0
        val background = if (low) fits[side] > 0.35f * total[side] && behindThere <= 0.3f * fits[side] else (0 until 4).count { fits[it] > 0.4f * total[it] } >= 3
        return if (background) count else 0
    }

    private fun sides(use: (Int) -> Boolean): IntArray {
        val s = intArrayOf(width, height, -1, -1)
        for (i in mm.indices) if (use(i)) { s[0] = min(s[0], i % width); s[1] = min(s[1], i / width); s[2] = max(s[2], i % width); s[3] = max(s[3], i / width) }
        return s
    }

    companion object {
        /** The rim of a box that is left out, as a share of its size. */
        private const val RIM = 0.2f
        /** One distance zone covers about 55 cells. */
        private const val MIN_CELLS = 24
        /** Neighbouring cells up to this much farther than the nearest one are the same surface. */
        private const val SAME = 1.2f
        private const val SAME_MM = 40f
        private const val SMALLEST_MM = 20f
        private const val FILLS = 0.6f
        /** Distances this far off a plane, as a share, still belong to it. */
        private const val FLAT = 0.09f
        private const val FLAT_MM = 8f
        /** A table or a wall covers at least this many of the 64 distance zones. */
        private const val MIN_ZONES = 7
        private const val BEHIND = 1.5f
        /** What lies behind an object is at least this much farther away. */
        private const val STEP = 1.2f
        private const val TRIES = 150
        private val SIDES = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)

        fun span(from: Float, to: Float, n: Int) = floor(from * n).toInt().coerceIn(0, n - 1)..(ceil(to * n).toInt() - 1).coerceIn(0, n - 1)
    }
}

/** The front of an object as the distance sensor sees it, [mm] away. */
internal class Surface(private val depths: Depths, private val cells: BooleanArray, val count: Int, val mm: Int, val box: Box) {
    /** The share of this surface that lies in [b]. */
    fun inside(b: Box): Float = covered(b) / count.toFloat()

    /** How well [b] fits this surface: 1 = exactly. */
    fun fit(b: Box): Float {
        val both = covered(b)
        return both / (count + (b.right - b.left) * depths.width * (b.bottom - b.top) * depths.height - both)
    }

    private fun covered(b: Box): Int {
        var n = 0
        for (y in Depths.span(b.top, b.bottom, depths.height)) for (x in Depths.span(b.left, b.right, depths.width)) if (cells[y * depths.width + x]) n++
        return n
    }
}
