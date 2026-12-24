package edu.saihs.touchsense.fusion

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The 64 distance readings as a low-resolution depth map in the camera's view (tools/pc_vision/fusion/depth.py,
 * section 3.5 of ALGORITHM.md). Depth is kept as 1/Z: a plane is linear in it, and so is the parallax. 0 = unknown.
 *
 * 1. The zone centres times Z go into the camera frame and onto the low-resolution picture.
 * 2. Two neighbouring zones whose depths differ by more than the edge ratio are "broken apart". The 7x7 quads
 *    become 98 triangles; only those with three unbroken sides are drawn, the nearest surface winning.
 * 3. The nearer zone at a break is a boundary zone: a small near surface anywhere in a zone decides its reading,
 *    so the reading only says "something this near is somewhere in here", and the real edge of the object lies
 *    inside the zone. The outermost zones and zones filled in from their neighbours are boundary zones too.
 *    Three zones in a row whose 1/Z lie on a line are one slope (a table top), not an edge.
 * 4. Every zone's footprint (its four corners times its Z) is painted far to near: which zone a pixel belongs to.
 *    Pixels of ordinary zones are certain; pixels of boundary zones are provisional; pixels no zone covers
 *    (the gap the parallax leaves, outside the sensor's view) are unknown.
 * 5. Depth spreads from the certain pixels to neighbours of similar brightness, so it stops at the edges the
 *    camera sees. A provisional pixel that meets its own surface is confirmed; one that meets a clearly
 *    farther depth is overwritten (the background showing inside the boundary zone); unknown pixels take anything.
 * 6. A boundary zone that lost nearly all its pixels to the background gets its reading back (the camera could
 *    not tell the edge; drawing a near object too large costs a rim of color, too small costs part of the object).
 *    What is still unknown is filled along the most similar brightness, the limit doubling each time.
 */
internal object DepthMap {
    private const val N = FusionCalib.ZONES
    private const val FIX = 3                    // corner coordinates are rounded to 1/8 pixel
    private const val MIN_COVER = 0.04           // a boundary zone that keeps less than this is given back whole
    private const val MAX_SLOPE = 1.8            // beyond this ratio between neighbours it is not one slope any more
    private const val INF = Float.POSITIVE_INFINITY

    /** 1/Z per pixel (0 = no data at all), how sure it is (1, 0.6 inside the sensor's view, 0.3 outside), and borrowed from outside the view. */
    class Result(val inv: FloatArray, val confidence: FloatArray, val borrowed: BooleanArray)

    /**
     * [z]: Z per zone, NaN = none. [measured]: false for zones filled in from their neighbours.
     * [k]: fx, fy, cx, cy of the [w] x [h] picture. [lum]: its brightness. [motion]: rotation that takes a point
     * of the camera frame at the time of the reading into the frame now; null = none.
     */
    fun build(
        tof: FusionCalib.Tof, z: FloatArray, measured: BooleanArray, k: DoubleArray, w: Int, h: Int, lum: ByteArray,
        motion: DoubleArray?, edgeRatio: Double, tau: Float, planar: Double,
    ): Result {
        val size = w * h
        val empty = Result(FloatArray(size), FloatArray(size), BooleanArray(size) { true })
        val valid = BooleanArray(N * N) { z[it].isFinite() && z[it] > 1f }
        if (valid.none { it }) return empty
        val zs = DoubleArray(N * N) { if (valid[it]) z[it].toDouble() else Double.NaN }

        val p = DoubleArray(3)
        val q = DoubleArray(3)
        // Ray (x, y, 1) of the sensor at depth d -> low-resolution pixel and 1/Z in the camera; false behind the camera.
        fun project(x: Double, y: Double, d: Double, out: DoubleArray): Boolean {
            Geometry.apply(tof.r, x * d, y * d, d, p)
            p[0] += tof.t[0]; p[1] += tof.t[1]; p[2] += tof.t[2]
            if (motion != null) { Geometry.apply(motion, p[0], p[1], p[2], q); p[0] = q[0]; p[1] = q[1]; p[2] = q[2] }
            if (!(p[2] > 1.0)) return false
            out[0] = k[0] * p[0] / p[2] + k[2]
            out[1] = k[1] * p[1] / p[2] + k[3]
            out[2] = 1.0 / p[2]
            return true
        }

        // 1-2. Mesh of the zone centres
        val u = DoubleArray(N * N)
        val v = DoubleArray(N * N)
        val invZone = DoubleArray(N * N)            // 1/Z of the zone's centre in the camera frame; 0 = not there
        val seen = BooleanArray(N * N)
        val o = DoubleArray(3)
        for (i in 0 until N * N) {
            seen[i] = valid[i] && project((i % N - tof.cx) / tof.fx, (i / N - tof.cy) / tof.fy, zs[i], o)
            if (seen[i]) { u[i] = o[0]; v[i] = o[1]; invZone[i] = o[2] }
        }
        val broken = breaks(zs, edgeRatio)
        val mesh = mesh(zs, broken, u, v, invZone, seen, w, h)

        // 4. Footprint of every zone, far to near
        val zone = FloatArray(size) { -1f }
        val order = (0 until N * N).filter { valid[it] }.sortedByDescending { zs[it] }
        val cornerX = FloatArray(4 * N * N)
        val cornerY = FloatArray(4 * N * N)
        var corners = 0
        val qx = IntArray(4)
        val qy = IntArray(4)
        for (i in order) {
            val x0 = (i % N - 0.5 - tof.cx) / tof.fx
            val x1 = (i % N + 0.5 - tof.cx) / tof.fx
            val y0 = (i / N - 0.5 - tof.cy) / tof.fy
            val y1 = (i / N + 0.5 - tof.cy) / tof.fy
            var whole = true
            for (c in 0..3) {
                if (!project(if (c == 1 || c == 2) x1 else x0, if (c >= 2) y1 else y0, zs[i], o)) { whole = false; break }
                cornerX[corners + c] = o[0].toFloat()
                cornerY[corners + c] = o[1].toFloat()
                qx[c] = Math.rint(o[0] * (1 shl FIX)).toInt()
                qy[c] = Math.rint(o[1] * (1 shl FIX)).toInt()
            }
            if (!whole) continue
            corners += 4
            Raster.fillConvexPoly(zone, w, h, qx, qy, 4, i.toFloat(), FIX)
        }
        if (corners == 0) return empty
        val hull = FloatArray(size)
        val around = Raster.convexHull(cornerX, cornerY, corners)
        Raster.fillConvexPoly(
            hull, w, h, IntArray(around.size) { Math.rint((cornerX[around[it]] * (1 shl FIX)).toDouble()).toInt() },
            IntArray(around.size) { Math.rint((cornerY[around[it]] * (1 shl FIX)).toDouble()).toInt() }, around.size, 1f, FIX,
        )

        // 3. Boundary zones, and how far each zone's own surface reaches: the farthest of itself and the neighbours
        //    on the same surface. Only something farther than that by the edge ratio is background.
        val edge = surfaceBreaks(zs, broken, planar)
        val unsure = frontZones(zs, edge)
        for (i in 0 until N * N) if (i / N == 0 || i / N == N - 1 || i % N == 0 || i % N == N - 1 || !measured[i]) unsure[i] = true
        val reach = DoubleArray(N * N) { if (valid[it]) 1.0 / zs[it] else Double.POSITIVE_INFINITY }
        val own = reach.copyOf()
        forEachPair { dir, a, b, at ->
            if (!edge[dir][at]) {
                reach[a] = min(reach[a], own[b])
                reach[b] = min(reach[b], own[a])
            }
        }

        val ratio = edgeRatio.toFloat()
        val inv = FloatArray(size)
        val limit = FloatArray(size)
        val certain = BooleanArray(size)
        for (i in 0 until size) {
            val zi = zone[i].toInt()
            if (zi < 0) { limit[i] = INF; continue }
            val reading = invZone[zi].toFloat()
            // The mesh counts only where it agrees with the zone's reading (parallax pushes far triangles behind near things).
            val m = mesh[i]
            inv[i] = if (m > 0 && max(m, reading) <= ratio * min(m, reading)) m else reading
            certain[i] = !unsure[zi]
            limit[i] = if (certain[i]) 0f else (reach[zi] / edgeRatio).toFloat()
        }
        val start = inv.copyOf()

        // 5. Spread from the certain pixels. A line one pixel wide (a tile joint, a cable) must not stop it: median first.
        val bright = Images.median3(lum, w, h).let { m -> FloatArray(size) { (m[it].toInt() and 0xFF).toFloat() } }
        spread(inv, limit, bright, w, h, tau, certain.copyOf(), ratio)
        // 6. Boundary zones the background took nearly all of
        val total = IntArray(N * N)
        val kept = IntArray(N * N)
        for (i in 0 until size) {
            val zi = zone[i].toInt()
            if (zi < 0 || certain[i]) continue
            total[zi]++
            if (inv[i] == start[i]) kept[zi]++
        }
        for (i in 0 until size) {
            val zi = zone[i].toInt()
            if (zi >= 0 && !certain[i] && total[zi] > 0 && kept[zi] < MIN_COVER * total[zi] && measured[zi]) inv[i] = start[i]
        }
        fillRest(inv, bright, w, h, tau)

        val confidence = FloatArray(size) { if (inv[it] <= 0) 0f else if (certain[it]) 1f else if (hull[it] > 0) 0.6f else 0.3f }
        return Result(inv, confidence, BooleanArray(size) { !(hull[it] > 0) })
    }

    // The four ways two zones can be neighbours: right, down, down-right, down-left. A pair is named by the
    // index [at] = row * 8 + column of its upper-left corner; for down-left the pair is (r, c+1)-(r+1, c).
    private val STEPS = arrayOf(intArrayOf(0, 1), intArrayOf(1, 0), intArrayOf(1, 1), intArrayOf(1, -1))

    private inline fun forEachPair(action: (dir: Int, a: Int, b: Int, at: Int) -> Unit) {
        for (dir in 0..3) {
            val dy = STEPS[dir][0]
            val dx = STEPS[dir][1]
            for (r in 0 until N - dy) for (c in 0 until N - abs(dx)) {
                val a = if (dx >= 0) r * N + c else r * N + c + 1
                action(dir, a, a + dy * N + dx, r * N + c)
            }
        }
    }

    /** Broken apart: the depth ratio is above [ratio], or one of the two has no value. */
    private fun breaks(z: DoubleArray, ratio: Double): Array<BooleanArray> {
        val out = Array(4) { BooleanArray(N * N) }
        forEachPair { dir, a, b, at -> out[dir][at] = !(max(z[a], z[b]) <= ratio * min(z[a], z[b])) }
        return out
    }

    /**
     * The breaks that are left when slopes are taken out. A plane is linear in 1/Z: three zones p, q, r in a row
     * with |1/Zp − 2/Zq + 1/Zr| ≤ planar · 1/Zq, and neighbours no more than [MAX_SLOPE] apart, are one surface.
     * A diagonal pair is one surface too when both steps around either corner next to it are.
     * Used only to tell boundary zones, not to draw the mesh: three readings in a line by chance are common.
     */
    private fun surfaceBreaks(z: DoubleArray, broken: Array<BooleanArray>, planar: Double): Array<BooleanArray> {
        if (planar <= 0) return broken
        val inv = DoubleArray(N * N) { 1.0 / z[it] }
        val out = Array(4) { broken[it].copyOf() }
        for (dir in 0..3) {
            val dy = STEPS[dir][0]
            val dx = STEPS[dir][1]
            val flat = BooleanArray(N * N)          // flat[q]: the three zones centred on q lie on a line
            for (r in dy until N - dy) for (c in abs(dx) until N - abs(dx)) {
                val q = inv[r * N + c]
                val p = inv[(r - dy) * N + c - dx]
                val s = inv[(r + dy) * N + c + dx]
                flat[r * N + c] = abs(p - 2 * q + s) <= planar * q &&
                    max(p, q) <= MAX_SLOPE * min(p, q) && max(q, s) <= MAX_SLOPE * min(q, s)
            }
            forEachPair { d, a, b, at -> if (d == dir) out[dir][at] = broken[dir][at] && !(flat[a] || flat[b]) }
        }
        val across = out[0]                         // (r, c)-(r, c+1)
        val down = out[1]                           // (r, c)-(r+1, c)
        for (r in 0 until N - 1) for (c in 0 until N - 1) {
            val at = r * N + c
            // quad a b / d e: a-b-e or a-d-e unbroken, then b-a-d or b-e-d
            val viaAE = !(across[at] || down[at + 1]) || !(down[at] || across[at + N])
            val viaBD = !(across[at] || down[at]) || !(down[at + 1] || across[at + N])
            out[2][at] = out[2][at] && !viaAE
            out[3][at] = out[3][at] && !viaBD
        }
        return out
    }

    /** Boundary zones: broken from a neighbour and the nearer of the two. */
    private fun frontZones(z: DoubleArray, broken: Array<BooleanArray>): BooleanArray {
        val front = BooleanArray(N * N)
        forEachPair { dir, a, b, at ->
            if (broken[dir][at]) {
                if (z[a] < z[b]) front[a] = true
                if (z[b] < z[a]) front[b] = true
            }
        }
        return front
    }

    /**
     * The triangles with three unbroken sides, drawn with 1/Z interpolated; where they overlap the nearest wins.
     * Every quad is cut along the diagonal whose ends are closer in depth.
     */
    private fun mesh(
        z: DoubleArray, broken: Array<BooleanArray>, u: DoubleArray, v: DoubleArray, inv: DoubleArray, seen: BooleanArray, w: Int, h: Int,
    ): FloatArray {
        val out = FloatArray(w * h)
        val tris = ArrayList<IntArray>()
        for (r in 0 until N - 1) for (c in 0 until N - 1) {
            val a = r * N + c
            val b = a + 1
            val d = a + N
            val e = d + 1
            val top = broken[0][a]
            val bottom = broken[0][d]
            val left = broken[1][a]
            val right = broken[1][b]
            val ae = broken[2][a]
            val bd = broken[3][a]
            val useAE = (!ae && bd) || (ae == bd && !(abs(1.0 / z[a] - 1.0 / z[e]) > abs(1.0 / z[b] - 1.0 / z[d])))
            if (useAE) {
                if (!(top || right || ae)) tris.add(intArrayOf(a, b, e))
                if (!(ae || bottom || left)) tris.add(intArrayOf(a, e, d))
            } else {
                if (!(top || bd || left)) tris.add(intArrayOf(a, b, d))
                if (!(right || bottom || bd)) tris.add(intArrayOf(b, e, d))
            }
        }
        tris.removeAll { t -> t.any { !seen[it] } }
        if (tris.isEmpty()) return out
        // Only pixels inside the box around all triangles are drawn at all.
        var xMin = Float.MAX_VALUE
        var xMax = -Float.MAX_VALUE
        var yMin = Float.MAX_VALUE
        var yMax = -Float.MAX_VALUE
        for (t in tris) for (i in t) {
            xMin = min(xMin, u[i].toFloat()); xMax = max(xMax, u[i].toFloat())
            yMin = min(yMin, v[i].toFloat()); yMax = max(yMax, v[i].toFloat())
        }
        val c0 = max(0, floor(xMin).toInt())
        val c1 = min(w - 1, ceil(xMax).toInt())
        val r0 = max(0, floor(yMin).toInt())
        val r1 = min(h - 1, ceil(yMax).toInt())
        for (t in tris) {
            val x0 = u[t[0]].toFloat(); val x1 = u[t[1]].toFloat(); val x2 = u[t[2]].toFloat()
            val y0 = v[t[0]].toFloat(); val y1 = v[t[1]].toFloat(); val y2 = v[t[2]].toFloat()
            val v0 = inv[t[0]].toFloat(); val v1 = inv[t[1]].toFloat(); val v2 = inv[t[2]].toFloat()
            val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
            if (!(abs(area) > 1e-6f)) continue
            // A pixel just outside counts as inside (-1e-4), so look one pixel past the triangle's own box.
            val xa = max(c0, floor(min(x0, min(x1, x2))).toInt() - 1)
            val xb = min(c1, ceil(max(x0, max(x1, x2))).toInt() + 1)
            val ya = max(r0, floor(min(y0, min(y1, y2))).toInt() - 1)
            val yb = min(r1, ceil(max(y0, max(y1, y2))).toInt() + 1)
            for (y in ya..yb) {
                val py = y.toFloat()
                for (x in xa..xb) {
                    val px = x.toFloat()
                    val w0 = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
                    val w1 = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
                    val w2 = 1f - w0 - w1
                    if (w0 >= -1e-4f && w1 >= -1e-4f && w2 >= -1e-4f) {
                        val value = w0 * v0 + w1 * v1 + w2 * v2
                        if (value > out[y * w + x]) out[y * w + x] = value
                    }
                }
            }
        }
        return out
    }

    /**
     * Depth moves to neighbours, one pixel a round in all 8 directions, until no pixel takes anything any more.
     *
     * [limit]: the largest 1/Z a pixel still accepts. Infinite = unknown, takes anything; 0 = settled; another
     * value = its depth is provisional, and a depth farther than this replaces it.
     * [tau]: only neighbours whose brightness differs by no more than this pass depth on.
     * [source]: the pixels that may give (null = all that have a value); a pixel that settles joins them.
     * [same] > 1: a provisional pixel whose neighbour's depth is within this ratio of its own keeps its value
     * and settles (one surface confirming itself).
     * Of several givers in one round the farthest wins. Changes [inv], [limit] and [source].
     */
    private fun spread(inv: FloatArray, limit: FloatArray, lum: FloatArray, w: Int, h: Int, tau: Float, source: BooleanArray?, same: Float) {
        val got = FloatArray(w * h)
        repeat(w + h) {
            var any = false
            for (y in 0 until h) for (x in 0 until w) {
                val i = y * w + x
                val lim = limit[i]
                var best = INF
                if (lim > 0f) {
                    val mine = inv[i]
                    for (dy in -1..1) {
                        val ny = y + dy
                        if (ny < 0 || ny >= h) continue
                        for (dx in -1..1) {
                            val nx = x + dx
                            if ((dy == 0 && dx == 0) || nx < 0 || nx >= w) continue
                            val j = ny * w + nx
                            if (!(abs(lum[i] - lum[j]) <= tau) || (source != null && !source[j])) continue
                            var cand = inv[j]
                            if (!(cand > 0f)) continue
                            cand = if (same > 1f && mine > 0f && cand <= mine * same && cand >= lim) mine else if (cand < lim) cand else INF
                            if (cand < best) best = cand
                        }
                    }
                }
                got[i] = best
                if (best < INF) any = true
            }
            if (!any) return
            for (i in got.indices) {
                if (got[i] < INF) {
                    inv[i] = got[i]
                    limit[i] = 0f
                    if (source != null) source[i] = true
                }
            }
        }
    }

    /** Fills what is still unknown: first along the most similar brightness, the limit doubling each time. */
    private fun fillRest(inv: FloatArray, lum: FloatArray, w: Int, h: Int, tau: Float) {
        val limit = FloatArray(inv.size) { if (inv[it] > 0) 0f else INF }
        var t = tau
        while (t < 600 && limit.any { it > 0 }) {
            spread(inv, limit, lum, w, h, t, null, 0f)
            t *= 2
        }
    }
}
