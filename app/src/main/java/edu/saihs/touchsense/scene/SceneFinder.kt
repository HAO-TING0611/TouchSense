package edu.saihs.touchsense.scene

import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.fusion.FusionFrame
import edu.saihs.touchsense.fusion.Geometry
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.HeatLevels
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Thing
import edu.saihs.touchsense.vision.Recognized
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.cos

/** Which functions are switched on, and their limits on the glove. */
class SceneSettings(val temperature: Boolean, val grasp: Boolean, val sharp: Boolean, val levels: HeatLevels, val sharpLimit: Float)

/** One marked picture: what to say ([scene]) and what to color ([heat]). */
class MarkedScene(val scene: Scene, val heat: HeatMap?)

/**
 * Turns one fused picture and what the recognition saw in it into a [Scene]. Keep one per video: it follows the
 * object the hand is reaching for from picture to picture.
 */
class SceneFinder(private val calib: FusionCalib) {
    private val tracker = TargetTracker()

    /**
     * [seen]: everything recognised in this picture, in the camera's own (distorted) coordinates; null when nothing was
     * looked for. [thermal]: the newest 32x24 thermal image in °C. [t]: when the picture arrived, in seconds.
     */
    fun find(f: FusionFrame, seen: List<Recognized>?, thermal: FloatArray?, s: SceneSettings, t: Double): MarkedScene {
        val things = seen.orEmpty().map { it.copy(box = straight(it.box)) }
        val depths = Depths(f, calib.camera)
        var target = if (s.grasp) tracker.next(candidates(things, depths, s), t) else { tracker.clear(); null }

        val map = if (s.temperature) HeatMap.of(f, s.levels) else null
        val spots = if (s.temperature && thermal != null && f.fade > 0) spots(thermal, s.levels, depths, target) else emptyList()
        val heat = map?.marks.orEmpty().toMutableList()
        for (spot in spots.filter { it.inside }) {
            val cold = spot.severity == Severity.COLD
            val i = heat.indices.filter { (heat[it].severity == Severity.COLD) == cold }.minByOrNull { spot.distance(heat[it].box) } ?: -1
            // Felt, but nothing on the picture to color: only its place is marked.
            if (i < 0 || spot.distance(heat[i].box) > SAME_PLACE) heat += HeatMark(spot.severity, spot.peakC, around(spot.x, spot.y), FloatArray(0))
            // Upsampling averages: the mark gets the reading itself, the number the glove and the home page use.
            else if (extreme(spot.severity, spot.peakC) > extreme(heat[i].severity, heat[i].peakC)) heat[i] = heat[i].let { HeatMark(spot.severity, spot.peakC, it.box, it.outline) }
        }
        val outside = spots.firstOrNull { !it.inside }?.let {
            val k = 0.5f / max(0.01f, max(abs(it.x - 0.5f), abs(it.y - 0.5f)))
            Outside(it.severity, it.peakC, 0.5f + (it.x - 0.5f) * k, 0.5f + (it.y - 0.5f) * k)
        }

        var sharp = if (!s.sharp) emptyList() else things.filter { it.hazard != null && it.confidence >= s.sharpLimit }
            .sortedByDescending { it.confidence }.map { SharpMark(it.hazard!!, it.thing, it.box) }
        target?.let { on ->
            // What belongs to the object the hand is reaching for goes on its label, as one temperature.
            fun belongs(i: Int): Boolean {
                val b = heat[i].box
                if (map == null || i >= map.marks.size) return (b.left + b.right) / 2 in on.box.left..on.box.right && (b.top + b.bottom) / 2 in on.box.top..on.box.bottom
                val (inside, covered) = map.overlap(i, on.box)
                return inside >= MOSTLY || covered >= MOSTLY
            }
            val own = heat.indices.filter(::belongs).map { heat[it] }
            val worst = own.maxByOrNull { it.severity.rank }
            val same = own.filter { (it.severity == Severity.COLD) == (worst?.severity == Severity.COLD) }
            val one = same.reduceOrNull(::join)
            if (one != null) { heat -= same.toSet(); heat += one }
            val edge = sharp.firstOrNull { it.box.overlap(on.box) >= SAME_OBJECT }
            target = on.copy(heat = one, hazard = edge?.hazard)
            if (edge != null) sharp = sharp - edge
        }
        heat.sortWith(compareByDescending<HeatMark> { it.severity.rank }.thenByDescending { extreme(it.severity, it.peakC) })
        return MarkedScene(Scene(target, heat, sharp, outside), map)
    }

    /** Two marks as one, with the more dangerous temperature. */
    private fun join(a: HeatMark, b: HeatMark): HeatMark {
        val worse = if (extreme(b.severity, b.peakC) > extreme(a.severity, a.peakC)) b else a
        val box = Box(min(a.box.left, b.box.left), min(a.box.top, b.box.top), max(a.box.right, b.box.right), max(a.box.bottom, b.box.bottom))
        return HeatMark(worse.severity, worse.peakC, box, a.outline + b.outline)
    }

    /** The higher, the more dangerous; only for comparing heat with heat, or cold with cold. */
    private fun extreme(s: Severity, c: Float) = if (s == Severity.COLD) -c else c

    // ---- What the hand may be reaching for

    private fun candidates(things: List<Recognized>, depths: Depths, s: SceneSettings): List<Candidate> {
        val surfaces = depths.surfaces(REACH_MM)
        val named = BooleanArray(surfaces.size)
        val out = ArrayList<Candidate>()
        fun first(mm: Int) = mm <= depths.nearestMm!! * 1.2f + 20
        fun asNear(mm: Int, other: Surface) = mm <= other.mm * 1.35f + 40
        for (r in things) {
            val mm = depths.of(r.box)
            // The surfaces that belong to this object: they fit the box, or lie inside it at about the same distance.
            val own = surfaces.indices.filter { val f = surfaces[it]; f.fit(r.box) >= FITS || f.inside(loose(r.box)) >= MOSTLY && mm != null && asNear(mm, f) }
            if (r.body) { if (r.confidence >= NAME_FROM) own.forEach { named[it] = true }; continue }       // a hand is not reaching for itself
            val front = own.maxByOrNull { surfaces[it].fit(r.box) }?.let { surfaces[it] }
            if (front == null && (if (mm == null) depths.nearestMm != null else mm > REACH_MM)) continue
            own.forEach { named[it] = true }
            // While sharp objects are recognised, a name such as "knife" must not appear without the warning.
            val sure = r.confidence >= if (s.sharp && r.hazard != null) max(NAME_FROM, s.sharpLimit) else NAME_FROM
            val x = (r.box.left + r.box.right) / 2 - 0.5f
            val y = (r.box.top + r.box.bottom) / 2 - 0.5f
            // A name counts more than being slightly nearer, but it does not bring something far behind to the front.
            val behind = if (front == null || asNear(front.mm, surfaces[0])) 0f else 0.35f
            val score = if (front != null) 0.15f * own.first() + 0.2f * (1 - front.fit(r.box)) + behind else 0.5f + hypot(x, y) * 0.7f + (mm ?: REACH_MM) / REACH_MM.toFloat() * 0.5f
            val z = front?.mm ?: mm
            out += Candidate(r.thing.takeIf { sure }, r.confidence, r.box, z, z != null && first(z), score)
        }
        surfaces.forEachIndexed { i, it -> if (!named[i]) out += Candidate(null, 0f, it.box, it.mm, first(it.mm), 0.15f * i + 0.35f) }
        return out
    }

    /** [b] with a margin: the distance sensor may sit a few degrees off. */
    private fun loose(b: Box) = Box(b.left - LOOSE, b.top - LOOSE, b.right + LOOSE, b.bottom + LOOSE)

    // ---- Dangerous temperatures in the thermal image itself

    /**
     * A group of connected thermal pixels, with its extreme temperature; [x], [y]: where it is hottest or coldest on the
     * picture (0-1), or, when no part of it is [inside], beyond the picture's edges.
     */
    private class Spot(val severity: Severity, val peakC: Float, val x: Float, val y: Float, val inside: Boolean) {
        fun distance(b: Box) = hypot(max(0f, max(b.left - x, x - b.right)), max(0f, max(b.top - y, y - b.bottom)))
    }

    /** The most dangerous first. */
    private fun spots(c: FloatArray, l: HeatLevels, depths: Depths, target: Target?): List<Spot> {
        val w = FusionCalib.THERMAL_W
        val z = (target?.distanceMm ?: depths.nearestMm ?: FAR_MM).toDouble()       // the parallax matters most for what is near
        val done = BooleanArray(c.size)
        val out = ArrayList<Spot>()
        val at = DoubleArray(2)
        for (start in c.indices) {
            val first = l.of(c[start])
            if (done[start] || first == null) continue
            val cold = first == Severity.COLD
            val cells = arrayListOf(start)
            done[start] = true
            var next = 0
            while (next < cells.size) {
                val i = cells[next++]
                for ((dx, dy) in NEIGHBOURS) {
                    val x = i % w + dx
                    val y = i / w + dy
                    if (x !in 0 until w || y !in 0 until c.size / w) continue
                    val j = y * w + x
                    if (!done[j] && l.of(c[j])?.let { (it == Severity.COLD) == cold } == true) { done[j] = true; cells += j }
                }
            }
            if (cells.size < MIN_SPOT) continue      // like the firmware: one bad pixel must not count
            val peak = if (cold) cells.minBy { c[it] } else cells.maxBy { c[it] }
            fun onPicture(i: Int): Boolean { onPicture(i % w, i / w, z, at); return at[0] in -MARGIN..1 + MARGIN && at[1] in -MARGIN..1 + MARGIN }
            val inside = cells.filter(::onPicture)
            // The middle of its hottest part: the one hottest pixel jumps about with the noise.
            val limit = if (cold) l.coldC else l.cautionC
            var x = 0.0
            var y = 0.0
            var sum = 0.0
            for (i in inside.ifEmpty { cells }) {
                val share = if (abs(c[peak] - limit) < 0.1f) 1f else (c[i] - limit) / (c[peak] - limit)
                val weight = share * share + 0.01
                onPicture(i)
                x += weight * at[0]
                y += weight * at[1]
                sum += weight
            }
            out += Spot(l.of(c[peak])!!, c[peak], (x / sum).toFloat(), (y / sum).toFloat(), inside.isNotEmpty())
        }
        return out.sortedWith(compareByDescending<Spot> { it.severity.rank }.thenByDescending { extreme(it.severity, it.peakC) })
    }

    /** Where the middle of a thermal pixel lies on the picture, for something [z] mm away. */
    private fun onPicture(column: Int, row: Int, z: Double, out: DoubleArray) {
        val th = calib.thermal
        val u = (column - th.cx) / th.fx
        val v = (row - th.cy) / th.fy
        val angle = hypot(u, v)
        val p = DoubleArray(3)
        if (!th.equidistant) Geometry.apply(th.r, u * z, v * z, z, p)
        else if (angle < 1e-9) Geometry.apply(th.r, 0.0, 0.0, z, p)
        else (z * sin(angle) / angle).let { Geometry.apply(th.r, u * it, v * it, z * cos(angle), p) }
        val c = calib.camera
        val depth = max(p[2] + th.t[2], 1.0)
        out[0] = (c.fx * (p[0] + th.t[0]) / depth + c.cx + 0.5) / c.width
        out[1] = (c.fy * (p[1] + th.t[1]) / depth + c.cy + 0.5) / c.height
    }

    /** About one thermal pixel around a point. */
    private fun around(x: Float, y: Float): Box {
        val cx = x.coerceIn(0.05f, 0.95f)
        val cy = y.coerceIn(0.05f, 0.95f)
        return Box(cx - 0.05f, cy - 0.05f, cx + 0.05f, cy + 0.05f)
    }

    // ---- The lens

    /** A box in the camera's own picture as the box around it in the picture without lens distortion. */
    private fun straight(b: Box): Box {
        val c = calib.camera
        if (!c.distorted) return b
        var left = 1f
        var top = 1f
        var right = 0f
        var bottom = 0f
        for (i in 0..8) {
            straight(c, b.left + (b.right - b.left) * (i % 3) / 2, b.top + (b.bottom - b.top) * (i / 3) / 2) { x, y ->
                left = min(left, x); right = max(right, x); top = min(top, y); bottom = max(bottom, y)
            }
        }
        return Box(left.coerceIn(0f, 1f), top.coerceIn(0f, 1f), right.coerceIn(0f, 1f), bottom.coerceIn(0f, 1f))
    }

    companion object {
        /** The glove guides the hand to objects up to this far away. */
        const val REACH_MM = GloveProtocol.NEAR_MAX_CM * 10
        /** From this confidence on the recognition's name is shown; below it is just "an object" (tools/pc_vision/README.md). */
        const val NAME_FROM = 0.5f
        /** How well a recognised box has to fit the nearest surface to be the same object. */
        private const val FITS = 0.25f
        private const val MOSTLY = 0.6f
        private const val LOOSE = 0.08f
        private const val SAME_OBJECT = 0.4f
        /** A thermal pixel lands this far off when the distance to it is only a guess, as a share of the picture. */
        private const val SAME_PLACE = 0.2f
        private const val FAR_MM = 500
        private const val MIN_SPOT = 2
        private const val MARGIN = 0.03
        private val NEIGHBOURS = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1, -1 to -1, 1 to -1, -1 to 1, 1 to 1)

        /** Where a point of the camera's own picture (0-1) lies in the picture without lens distortion. */
        fun straight(c: FusionCalib.Camera, x: Float, y: Float, use: (Float, Float) -> Unit) {
            val p = DoubleArray(2)
            Geometry.straighten(c.dist, (x * c.width - 0.5 - c.cx) / c.fx, (y * c.height - 0.5 - c.cy) / c.fy, p)
            use(((p[0] * c.fx + c.cx + 0.5) / c.width).toFloat(), ((p[1] * c.fy + c.cy + 0.5) / c.height).toFloat())
        }
    }
}

/** Something the hand may be reaching for in one picture; the lowest [score] is the likeliest. */
internal class Candidate(val thing: Thing?, val confidence: Float, val box: Box, val mm: Int?, val nearest: Boolean, val score: Float)

/** Keeps the marked object the same from picture to picture while it is there, and its name steady. */
internal class TargetTracker {
    private var current: Target? = null
    private var challenged = false
    private var missed = false
    private var last = Double.NEGATIVE_INFINITY
    private val votes = HashMap<Thing, Float>()

    fun clear() { current = null; challenged = false; missed = false; votes.clear() }

    fun next(candidates: List<Candidate>, t: Double): Target? {
        val best = candidates.minByOrNull { it.score }
        val same = current?.let { c -> candidates.filter { it.box.overlap(c.box) >= 0.3f || it.thing != null && it.thing == c.thing }.minByOrNull { it.score } }
        // Missing in one picture only is noise in the distances, unless something nearer has come up.
        val old = current
        if (same == null && old != null && !missed && t - last < SLOW_S && (best?.mm == null || old.distanceMm == null || best.mm > old.distanceMm * NEARER)) {
            missed = true
            last = t
            return old
        }
        missed = false
        // Another object has to be the likeliest one in two pictures in a row, unless the pictures come slowly.
        val keep = same != null && (same === best || !challenged && t - last < SLOW_S)
        challenged = keep && same !== best
        last = t
        val pick = if (keep) same else best
        if (pick == null) { clear(); return null }
        if (pick !== same) votes.clear()
        votes.replaceAll { _, v -> v * KEPT }
        pick.thing?.let { votes[it] = (votes[it] ?: 0f) + pick.confidence }
        val name = votes.maxByOrNull { it.value }?.takeIf { it.value >= FORGOTTEN }?.key
        return Target(name, pick.box, pick.mm, pick.nearest).also { current = it }
    }

    private companion object {
        const val SLOW_S = 0.6
        const val NEARER = 0.8f
        /** A name loses this much of its weight with every picture, and is gone below [FORGOTTEN]. */
        const val KEPT = 0.7f
        const val FORGOTTEN = 0.2f
    }
}
