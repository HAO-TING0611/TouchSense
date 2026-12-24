package edu.saihs.touchsense.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The result that counts, against the ground truth of the synthetic scenes: the centre of the hot spot must be
 * within one thermal pixel of the hot object at 150, 300, 600 and 1200 mm (the PC version's own target), and
 * the other measures of tools/pc_vision/fusion/evaluate.py are printed next to the PC version's.
 *
 * "As the app runs" uses the app's own estimate of the camera's motion. "PC's shifts" replays the shifts the
 * PC version measured, to show that the rest computes the same.
 */
class FusionOutcomeTest {
    private fun line(label: String, s: Golden.Scores) =
        "%-22s centre %6.2f px / %5.3f cells | depth %6.1f mm / %5.2f %% | false color %5.2f %% | missed %5.1f %% | peak %5.1f °C"
            .format(label, s.centroidPx, s.centroidCells, s.depthMm, s.depthPct, s.falseHotPct, s.missedPct, s.peakC)

    private fun pcLine(label: String, pc: Map<String, Double?>) =
        "%-22s centre %6.2f px / %5.3f cells | depth %6.1f mm / %5.2f %% | false color %5.2f %% | missed %5.1f %% | peak %5.1f °C"
            .format(label, pc["centroid_px"], pc["centroid_cells"], pc["depth_mm"], pc["depth_pct"], pc["false_hot_pct"], pc["missed_pct"], pc["peak_c"])

    /** Scores of the last judged picture of [name]. */
    private fun score(g: Golden, options: FusionOptions = FusionOptions(), pcShifts: Boolean): Golden.Scores {
        val info = g.frames.last()
        return g.score(Golden.Full(g.Replay(options, pcShifts).frames.getValue(info.rgb)), info)
    }

    private fun sameAsPc(name: String, mine: Golden.Scores, pc: Map<String, Double?>) {
        // Both sum 307200 pixels, one in single and one in double precision; a pixel on a threshold may fall either way.
        assertEquals("$name centre", pc["centroid_px"]!!, mine.centroidPx, 0.02)
        assertEquals("$name depth", pc["depth_mm"]!!, mine.depthMm, 0.01)
        assertEquals("$name depth %", pc["depth_pct"]!!, mine.depthPct, 0.001)
        assertEquals("$name false color", pc["false_hot_pct"]!!, mine.falseHotPct, 0.002)
        assertEquals("$name missed", pc["missed_pct"]!!, mine.missedPct, 0.05)
        assertEquals("$name peak", pc["peak_c"]!!, mine.peakC.toDouble(), 0.001)
    }

    @Test
    fun hotSpotWithinOneThermalPixelAtEveryDistance() {
        for (name in listOf("cup_150", "cup_300", "cup_600", "cup_1200")) {
            val g = Golden(name)
            val info = g.frames.last()
            val app = score(g, pcShifts = false)
            val replayed = score(g, pcShifts = true)
            println(name)
            println(line("  Kotlin, as the app runs", app))
            println(line("  Kotlin, PC's shifts", replayed))
            println(pcLine("  PC", info.pc))
            assertTrue("$name: ${app.centroidCells} cells", app.centroidCells <= 1.0)
            assertTrue("$name: ${replayed.centroidCells} cells", replayed.centroidCells <= 1.0)
            sameAsPc(name, replayed, info.pc)
        }
    }

    @Test
    fun depthAloneWithoutEdgeGuidance() {
        // "Depth only": per-pixel registration, but nothing snaps to edges. This is the registration error itself.
        val raw = FusionOptions(unmix = false, sigmaLum = 1e6, sigmaDepth = 1e6)
        for (name in listOf("cup_150", "cup_300", "cup_600", "cup_1200")) {
            val g = Golden(name)
            val app = score(g, raw, pcShifts = false)
            val replayed = score(g, raw, pcShifts = true)
            println(name)
            println(line("  Kotlin, as the app runs", app))
            println(line("  Kotlin, PC's shifts", replayed))
            println(pcLine("  PC", g.frames.last().pcRaw!!))
            assertTrue("$name: ${app.centroidCells} cells", app.centroidCells <= 1.0)
            sameAsPc(name, replayed, g.frames.last().pcRaw!!)
        }
    }

    @Test
    fun clutteredTable() {
        // A cold can in front of a hot cup: the part of the cup the thermal camera cannot see must stay uncolored.
        val g = Golden("clutter")
        val app = score(g, pcShifts = false)
        val replayed = score(g, pcShifts = true)
        println("clutter")
        println(line("  Kotlin, as the app runs", app))
        println(line("  Kotlin, PC's shifts", replayed))
        println(pcLine("  PC", g.frames.last().pc))
        sameAsPc("clutter", replayed, g.frames.last().pc)
        assertTrue("false color ${app.falseHotPct}", app.falseHotPct <= 1.0)
    }

    @Test
    fun lensDistortion() {
        // The same cup at 300 mm through a lens with barrel distortion. The PC version straightens the picture with
        // OpenCV's remap (1/32 pixel steps), the app with a plain bilinear one: grey values differ by a level here
        // and there, so the two are compared by their results.
        val g = Golden("lens")
        val info = g.frames.last()
        val frame = g.Replay().frames.getValue(info.rgb)
        val lum = g.bytes("f${info.rgb}_lum_low")
        var off = 0
        for (i in lum.indices) {
            val d = abs((lum[i].toInt() and 0xFF) - frame.depthLow[i * 4 + 2].toInt())
            assertTrue("brightness of cell $i differs by $d", d <= 1)
            if (d != 0) off++
        }
        val mine = g.score(Golden.Full(frame), info)
        val app = score(g, pcShifts = false)
        println("lens: $off of ${lum.size} low-resolution brightness values differ by one level")
        println(line("  Kotlin, as the app runs", app))
        println(line("  Kotlin, PC's shifts", mine))
        println(pcLine("  PC", info.pc))
        assertTrue("${app.centroidCells} cells", app.centroidCells <= 1.0)
        assertEquals("centre", info.pc["centroid_px"]!!, mine.centroidPx, 1.0)
        assertEquals("depth %", info.pc["depth_pct"]!!, mine.depthPct, 0.3)
        assertEquals("false color", info.pc["false_hot_pct"]!!, mine.falseHotPct, 0.2)
        assertEquals("missed", info.pc["missed_pct"]!!, mine.missedPct, 1.0)
    }

    @Test
    fun speedOfTheProcessorStage() {
        // Indicative only: this is a desktop JVM, not a phone. The first rounds warm the JIT up.
        for (name in listOf("cup_150", "cup_300", "pan8")) {
            val g = Golden(name)
            repeat(3) { g.Replay(pcShifts = false) }
            val ms = (1..5).flatMap { g.Replay(pcShifts = false).renderMs }
            println("$name: Fusion.render %.1f ms on average, %.1f ms at most, over ${ms.size} pictures".format(ms.average(), ms.max()))
            assertTrue("$name takes ${ms.average()} ms", ms.average() < 250)
        }
    }
}
