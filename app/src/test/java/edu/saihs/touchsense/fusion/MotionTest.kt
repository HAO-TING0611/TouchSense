package edu.saihs.touchsense.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/** The app's own estimate of the camera's motion (phase correlation), which stands in for OpenCV's phaseCorrelate. */
class MotionTest {
    /** Smooth random blotches of two sizes, moved right by [dx] and down by [dy] pixels. */
    private fun picture(w: Int, h: Int, dx: Double, dy: Double) = FloatArray(w * h) {
        val x = it % w - dx + 100
        val y = it / w - dy + 100
        (128 + 60 * noise(x / 9, y / 9) + 30 * noise(x / 3 + 40, y / 3)).toFloat()
    }

    /** Values from -1 to 1 on a grid of whole numbers, blended smoothly in between. */
    private fun noise(x: Double, y: Double): Double {
        fun corner(i: Double, j: Double) = (sin(i * 12.9898 + j * 78.233) * 43758.5453).let { it - floor(it) }
        val i = floor(x)
        val j = floor(y)
        val fx = (x - i).let { it * it * (3 - 2 * it) }
        val fy = (y - j).let { it * it * (3 - 2 * it) }
        return ((corner(i, j) * (1 - fx) + corner(i + 1, j) * fx) * (1 - fy) + (corner(i, j + 1) * (1 - fx) + corner(i + 1, j + 1) * fx) * fy) * 2 - 1
    }

    @Test
    fun findsAKnownShiftWithItsSign() {
        for ((dx, dy) in listOf(3.0 to 0.0, 0.0 to -2.0, 6.9 to 1.0, -4.5 to 2.25, 0.4 to -0.3)) {
            val phase = PhaseCorrelation(80, 60)
            assertNull(phase.next(picture(80, 60, 0.0, 0.0)))
            val shift = phase.next(picture(80, 60, dx, dy))!!     // the content moved right by dx and down by dy
            println("moved by ($dx, $dy): measured (%.3f, %.3f), response %.2f".format(shift.dx, shift.dy, shift.response))
            // Up to 2 pixels the 5x5 values around the peak still hold some of the correlation of the window with
            // itself, which does not move: that pulls the result towards zero by about a tenth (in OpenCV as well).
            assertEquals("dx for ($dx, $dy)", dx, shift.dx, 0.1 + 0.15 * abs(dx))
            assertEquals("dy for ($dx, $dy)", dy, shift.dy, 0.1 + 0.15 * abs(dy))
            assertTrue("response ${shift.response}", shift.response > 0.3)
        }
    }

    @Test
    fun agreesWithOpenCv() {
        // OpenCV's result for every pair of consecutive camera pictures, computed on untouched copies. It works in
        // single precision, this in double.
        var worst = 0.0
        for (name in listOf("pan8", "cup_150", "cup_300", "clutter")) {
            val g = Golden(name)
            val lum = g.bytes("lum_low_all")
            val want = g.shifts("shifts_clean")
            val phase = PhaseCorrelation(80, 60)
            for (k in want.indices) {
                val mine = phase.next(FloatArray(4800) { (lum[k * 4800 + it].toInt() and 0xFF).toFloat() })
                val cv = want[k]
                if (cv == null) { assertNull(mine); continue }
                worst = maxOf(worst, abs(mine!!.dx - cv.dx), abs(mine.dy - cv.dy))
                assertEquals("$name $k dx", cv.dx, mine.dx, 1e-3)
                assertEquals("$name $k dy", cv.dy, mine.dy, 1e-3)
                assertEquals("$name $k response", cv.response, mine.response, 1e-3)
            }
        }
        println("phase correlation: at most %.1e pixel from OpenCV's".format(worst))
    }

    @Test
    fun aCameraAtRestDoesNotDrift() {
        // Below 0.1 pixel a shift is taken as noise and not added up.
        for (name in listOf("cup_150", "cup_300", "cup_600", "cup_1200", "clutter")) {
            val g = Golden(name)
            val lum = g.bytes("lum_low_all")
            val phase = PhaseCorrelation(80, 60)
            var largest = 0.0
            for (k in 0 until lum.size / 4800) {
                val shift = phase.next(FloatArray(4800) { (lum[k * 4800 + it].toInt() and 0xFF).toFloat() }) ?: continue
                largest = maxOf(largest, hypot(shift.dx, shift.dy))
            }
            println("$name: largest shift between pictures of the still scene %.3f pixel".format(largest))
            assertTrue("$name moves by $largest", largest < 0.1)
        }
    }

    @Test
    fun followsAPanningCamera() {
        // The camera sweeps past a hot cup at 57° a second while the thermal image is up to 0.25 s old.
        val g = Golden("pan8")
        fun errors(options: FusionOptions, pcShifts: Boolean): List<Double> {
            val replay = g.Replay(options, pcShifts)
            return g.frames.map { g.score(Golden.Full(replay.frames.getValue(it.rgb)), it).centroidCells }
        }
        val app = errors(FusionOptions(), pcShifts = false)
        val replayed = errors(FusionOptions(), pcShifts = true)
        val off = errors(FusionOptions(motionComp = false), pcShifts = false)
        val pc = g.frames.map { it.pc["centroid_cells"]!! }
        val pcOff = g.frames.map { it.pcNoMotion!!["centroid_cells"]!! }
        fun row(label: String, e: List<Double>) = println("  %-34s mean %.3f, worst %.3f cells  %s".format(label, e.average(), e.max(), e.joinToString(" ") { "%.2f".format(it) }))
        println("pan8, centre of the hot spot over ${app.size} pictures")
        row("Kotlin, as the app runs", app)
        row("Kotlin, PC's shifts", replayed)
        row("PC", pc)
        row("Kotlin, no motion compensation", off)
        row("PC, no motion compensation", pcOff)
        assertTrue("worst ${app.max()} cells", app.max() <= 1.0)
        assertTrue("mean ${app.average()} cells", app.average() <= 0.25)
        assertTrue("compensation helps", app.average() < off.average() / 4)
        for (i in pc.indices) assertEquals("picture $i", pc[i], replayed[i], 0.01)
        for (i in pcOff.indices) assertEquals("picture $i without compensation", pcOff[i], off[i], 0.01)
    }
}
