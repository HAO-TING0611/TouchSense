package edu.saihs.touchsense.fusion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.CRC32
import kotlin.math.abs

/**
 * Every stage of the Kotlin port against what the PC version computed for the same sensor data
 * (tools/pc_vision/fusion/export_golden.py). The camera's shifts are the ones the PC version measured, so
 * that both work on the same geometry; the app's own shift estimate is tested in MotionTest.
 *
 * Where the tests ask for equality the two versions do the same arithmetic in the same order. Where they
 * allow a difference, the reason is given at the limit.
 */
class FusionStagesTest {
    private fun eachFrame(name: String, check: (Golden, Golden.FrameInfo, FusionFrame, String) -> Unit) {
        val g = Golden(name)
        val replay = g.Replay()
        for (info in g.frames) check(g, info, replay.frames.getValue(info.rgb), "f${info.rgb}_")
    }

    private fun all(check: (Golden, Golden.FrameInfo, FusionFrame, String) -> Unit) = SCENARIOS.forEach { eachFrame(it, check) }

    @Test
    fun brightnessIsTheSameToTheLastBit() = all { g, info, frame, p ->
        // Integer arithmetic with OpenCV's rounding: blur, then 8x8 averages.
        val crc = CRC32().apply { update(frame.guide) }.value
        assertEquals("${g.name} $p guide", info.guideCrc, crc)
        val lum = g.bytes(p + "lum_low")
        for (i in lum.indices) assertEquals("${g.name} $p lum_low[$i]", lum[i].toInt() and 0xFF, frame.depthLow[i * 4 + 2].toInt())
    }

    @Test
    fun lowResolutionDepthMatches() = all { g, _, frame, p ->
        val inv = g.floats(p + "inv_low")
        val conf = g.floats(p + "conf_low")
        val borrowed = g.flags(p + "extrap_low")
        var differ = 0
        for (i in inv.indices) {
            val mineConf = frame.depthLow[i * 4 + 1]
            val mineInv = if (mineConf > 0) frame.depthLow[i * 4] / mineConf else 0f
            // inv · conf / conf is not always inv again: one unit in the last place.
            val same = abs(mineInv - inv[i]) <= 2e-7f * inv[i] && mineConf == conf[i] && (frame.thermalLow[i * 4 + 3] > 0) == borrowed[i]
            if (!same) differ++
        }
        println("${g.name} $p low-res depth: $differ of ${inv.size} cells differ")
        // Static scenes: identical. Moving scenes: the PC version multiplies by the rotation with a BLAS routine
        // whose last bit can differ; a corner that then rounds to the other 1/8 pixel moves a zone border by one cell.
        assertTrue("${g.name} $p: $differ cells differ", differ <= if (g.moving) inv.size / 100 else 0)
    }

    @Test
    fun depthAtTheCellCentresMatches() = all { g, _, frame, p ->
        // The full-resolution depth map, sampled at the 4800 cell centres, in single precision.
        val want = g.floats(p + "inv_pick")
        val code = g.bytes(p + "code_low")
        val shade = FusionShade(frame)
        var worst = 0.0
        var codes = 0
        var far = 0
        for (i in want.indices) {
            val x = i % frame.lowW * 8 + 4
            val y = i / frame.lowW * 8 + 4
            val mine = shade.inverseDepth(x, y)
            val rel = if (want[i] > 0) abs(mine - want[i]) / want[i].toDouble() else if (mine == 0f) 0.0 else 1.0
            if (rel > 1e-5) far++ else worst = maxOf(worst, rel)
            if (frame.depthLow[i * 4 + 3].toInt() != (code[i].toInt() and 0xFF)) codes++
        }
        println("${g.name} $p depth at cell centres: worst %.2e, $far beyond 1e-5, $codes depth codes differ".format(worst))
        // Nine products summed in single precision; OpenCV may fuse multiply and add. A depth code flips when
        // the logarithm lands within that error of a whole number.
        assertTrue("${g.name} $p: $far cells off", far <= if (g.moving) want.size / 100 else 0)
        assertTrue("${g.name} $p: $codes codes differ", codes <= if (g.moving) want.size / 50 else 2)
    }

    @Test
    fun registrationMatches() = all { g, _, frame, p ->
        val tc = g.floats(p + "tc_low")
        val c = g.floats(p + "c_low")
        val hidden = g.floats(p + "occ_low")
        var differ = 0
        var worst = 0f
        for (i in tc.indices) {
            val q = i * 4
            if (frame.thermalLow[q + 1] != c[i] || frame.thermalLow[q + 2] != hidden[i]) { differ++; continue }
            val d = abs(frame.thermalLow[q] - tc[i])
            if (d > 0.01f) differ++ else worst = maxOf(worst, d)
        }
        println("${g.name} $p registration: $differ of ${tc.size} cells differ, others within %.1e °C".format(worst))
        // Weight and visibility are yes/no decisions on single-precision numbers: a handful can tip.
        assertTrue("${g.name} $p: $differ cells differ", differ <= if (g.moving) tc.size / 50 else tc.size / 500)
    }

    @Test
    fun fullResolutionMatches() = all { g, info, frame, p ->
        if (!info.full) return@all
        val full = Golden.Full(frame)
        val depth = g.ints(p + "depth8")
        val temp = g.ints(p + "temp100")
        val hidden = g.flags(p + "occluded")
        var depthOff = 0
        var tempOff = 0
        var hiddenOff = 0
        var known = 0
        for (i in depth.indices) {
            val d = full.depthMm(i)
            val mine = if (d.isNaN()) 0 else Math.rint(d * 8.0).toInt()
            // The file holds mm x 8 and °C x 100 as whole numbers: one step of rounding is no difference.
            if (abs(mine - depth[i]) > 1) depthOff++
            val t = if (full.temp[i].isNaN()) -32768 else Math.rint(full.temp[i] * 100.0).toInt()
            if (temp[i] != -32768) known++
            if (abs(t - temp[i]) > 1) tempOff++
            if (full.hidden[i] != hidden[i]) hiddenOff++
        }
        val n = depth.size
        println("${g.name} $p full resolution: depth $depthOff, temperature $tempOff, hidden $hiddenOff of $n pixels differ ($known with a temperature)")
        val limit = if (g.moving) n / 100 else n / 2000
        assertTrue("${g.name} $p depth: $depthOff", depthOff <= limit)
        assertTrue("${g.name} $p temperature: $tempOff", tempOff <= limit)
        assertTrue("${g.name} $p hidden: $hiddenOff", hiddenOff <= limit)
    }

    @Test
    fun filtersMatch() = SCENARIOS.forEach { name ->
        // The same single-precision arithmetic in the same order: the Kalman filter per zone and the smoothed thermal
        // image. For every judged camera picture: the newest samples that had arrived and were not taken after it.
        val g = Golden(name)
        val tofFilter = TofFilter()
        val thermalFilter = ThermalFilter()
        val tofs = ArrayList<Pair<Double, TofFilter.Zones>>()
        val thermals = ArrayList<Pair<Double, FloatArray>>()
        val kind = g.bytes("ev_kind")
        var checked = 0
        for (e in kind.indices) {
            val i = g.ints("ev_index")[e]
            val t = g.doubles("ev_t")[e]
            when (kind[e].toInt()) {
                1 -> (t - g.calib.latency("tof")).let { at -> tofs.add(at to tofFilter.update(FloatArray(64) { g.ints("tof")[i * 64 + it].toFloat() }, at)) }
                2 -> thermals.add(t - g.calib.latency("thermal") to thermalFilter.update(FloatArray(768) { g.ints("thermal_c100")[i * 768 + it] / 100f }))
                else -> if (g.frames.any { it.rgb == i }) {
                    val taken = t - g.calib.latency("rgb") + 1e-6
                    val zones = tofs.last { it.first <= taken }.second
                    assertArrayEquals("$name f$i distances", g.floats("f${i}_tof_z"), zones.z, 0f)
                    assertArrayEquals("$name f$i measured", g.flags("f${i}_tof_ok"), zones.measured)
                    assertArrayEquals("$name f$i thermal", g.floats("f${i}_thermal"), thermals.last { it.first <= taken }.second, 0f)
                    checked++
                }
            }
        }
        assertEquals(name, g.frames.size, checked)
    }

    @Test
    fun colorScaleAndAgesMatch() = all { g, info, frame, _ ->
        assertEquals(g.name, info.pc.getValue("ambient_c")!!, frame.ambientC.toDouble(), 0.0)
        assertEquals(g.name, info.pc.getValue("age_tof")!!, frame.ageTofS!!, 1e-12)
        assertEquals(g.name, info.pc.getValue("age_thermal")!!, frame.ageThermalS!!, 1e-12)
    }

    @Test
    fun palettesMatch() {
        val g = Golden("cup_300")
        val turbo = g.bytes("pal_turbo")
        val iron = g.bytes("pal_iron")
        var ironOff = 0
        for (i in 0 until 256) for (ch in 0..2) {
            assertEquals("turbo $i", turbo[i * 3 + ch].toInt() and 0xFF, Palettes.turbo[i] shr (16 - 8 * ch) and 0xFF)
            // The app's iron palette (as in HeatVision.kt) interpolates in single precision, the PC version in
            // double: before the fraction is cut off, that is one level in some entries.
            val d = abs((iron[i * 3 + ch].toInt() and 0xFF) - (Palettes.iron[i] shr (16 - 8 * ch) and 0xFF))
            assertTrue("iron $i", d <= 1)
            if (d != 0) ironOff++
        }
        println("iron palette: $ironOff of 768 values differ by one level from the PC version's")
    }

    @Test
    fun colorsMatchInEveryMode() {
        for (name in listOf("cup_300", "clutter")) {
            val g = Golden(name)
            val frame = g.Replay().frames.getValue(g.frames.last().rgb)
            val shade = FusionShade(frame)
            val rgb = g.bytes("rgb")
            val edges = g.flags("img_edges")
            val p = FusionShade.Pixel()
            for (mode in listOf(FusionMode.OVERLAY, FusionMode.DEPTH, FusionMode.THERMAL, FusionMode.RGB)) {
                val want = if (mode == FusionMode.RGB) rgb else g.bytes("img_" + mode.name.lowercase())
                var off = 0
                var compared = 0
                for (y in 0 until g.height) for (x in 0 until g.width) {
                    val i = y * g.width + x
                    // The PC version draws Canny edges over the thermal picture, the app a Sobel threshold: leave both out.
                    if (mode == FusionMode.THERMAL && (edges[i] || shade.edge(x, y))) continue
                    shade.pixel(x, y, p)
                    val camera = (rgb[i * 3].toInt() and 0xFF shl 16) or (rgb[i * 3 + 1].toInt() and 0xFF shl 8) or (rgb[i * 3 + 2].toInt() and 0xFF)
                    val mine = shade.color(mode, x, y, camera, p)
                    compared++
                    for (ch in 0..2) if (abs((mine shr (16 - 8 * ch) and 0xFF) - (want[i * 3 + ch].toInt() and 0xFF)) > LEVELS) { off++; break }
                }
                println("$name $mode: $off of $compared pixels differ by more than $LEVELS levels")
                // More than that only where a temperature or depth that differs in the last digit picks the next palette entry.
                assertTrue("$name $mode: $off pixels", off <= compared / 1000)
            }
        }
    }

    private companion object {
        val SCENARIOS = listOf("cup_150", "cup_300", "cup_600", "cup_1200", "clutter", "pan8")
        /** One level for the iron palette (see [palettesMatch]) and one for rounding the blend. */
        const val LEVELS = 2
    }
}
