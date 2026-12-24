package edu.saihs.touchsense.scene

import edu.saihs.touchsense.fusion.Fusion
import edu.saihs.touchsense.fusion.FusionFrame
import edu.saihs.touchsense.fusion.Geometry
import edu.saihs.touchsense.fusion.Golden
import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.HeatLevels
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Thing
import edu.saihs.touchsense.vision.Recognized
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** What is marked on the synthetic scenes of the fusion tests: a hot cup in front of a wall, and a cluttered table. */
class SceneFinderTest {
    private val levels = HeatLevels(cautionC = 45f, warningC = 70f, criticalC = 90f, coldC = 5f)
    private val everything = SceneSettings(temperature = true, grasp = true, sharp = true, levels, sharpLimit = 0.5f)

    /** The last judged picture of a scene with what the sensors saw, and where the hot object really is. */
    private class Shot(name: String) {
        val g = Golden(name)
        private val info = g.frames.last()
        private val replay = g.Replay()
        val frame: FusionFrame = replay.frames.getValue(info.rgb)
        /** The camera picture it was made from. */
        val gray = (g.width * g.height).let { n -> g.ints("gray_of")[info.rgb].let { g.bytes("gray").copyOfRange(it * n, (it + 1) * n) } }
        val thermal: FloatArray
        val hot: Box = truth(g.hot)

        init {
            val kind = g.bytes("ev_kind")
            val index = g.ints("ev_index")
            val end = kind.indices.first { kind[it].toInt() == 0 && index[it] == info.rgb }
            thermal = g.thermal(index[(0 until end).last { kind[it].toInt() == 2 }])
        }

        /** The box around the visible pixels of object [id]. */
        fun truth(id: Int): Box {
            val n = g.width * g.height
            val mine = (0 until n).filter { (g.bytes("truth_obj")[info.truth * n + it].toInt() and 0xFF) == id }
            val x = mine.map { it % g.width }
            val y = mine.map { it / g.width }
            return Box(x.min() / g.width.toFloat(), y.min() / g.height.toFloat(), (x.max() + 1f) / g.width, (y.max() + 1f) / g.height)
        }

        /** The next picture after one of the sensors broke. */
        fun after(broken: Fusion.() -> Unit): FusionFrame { replay.fusion.broken(); return replay.fusion.render(gray, g.doubles("ev_t").last() + 0.1) }

        fun marked(s: SceneSettings, vararg seen: Recognized, thermal: FloatArray = this.thermal) = SceneFinder(g.calib).find(frame, seen.toList(), thermal, s, 1.0)
    }

    private fun thing(thing: Thing?, confidence: Float, box: Box, hazard: Hazard? = null, body: Boolean = false) = Recognized(thing, hazard, body, confidence, box)
    private val corner = Box(0.02f, 0.02f, 0.2f, 0.2f)

    @Test
    fun framesTheNearestObjectWithoutKnowingWhatItIs() {
        for ((name, mm) in listOf("cup_150" to 150, "cup_300" to 300, "cup_600" to 600)) {
            val shot = Shot(name)
            val target = shot.marked(everything).scene.target
            println("$name: $target, truth ${shot.hot}")
            assertNotNull(name, target)
            assertNull(name, target!!.thing)
            assertTrue(name, target.nearest)
            assertEquals(name, mm.toDouble(), target.distanceMm!!.toDouble(), mm * 0.1)
            assertTrue("$name: overlap ${target.box.overlap(shot.hot)}", target.box.overlap(shot.hot) > 0.5f)
        }
    }

    @Test
    fun framesNothingOutOfReach() = assertNull(Shot("cup_1200").marked(everything).scene.target)

    @Test
    fun saysNoDistanceOnceTheSensorBroke() {
        val shot = Shot("cup_300")
        val finder = SceneFinder(shot.g.calib)
        val cup = listOf(thing(Thing.CUP, 0.8f, shot.hot))
        assertNotNull(finder.find(shot.frame, cup, shot.thermal, everything, 1.0).scene.target!!.distanceMm)
        val scene = finder.find(shot.after(Fusion::forgetTof), cup, shot.thermal, everything, 1.1).scene
        println("without distance: ${scene.target}, heat ${scene.heat.map { "${it.severity} ${it.peakC} in ${it.box}" }}, truth ${shot.hot}")
        assertEquals(Thing.CUP, scene.target!!.thing)
        assertNull(scene.target.distanceMm)
        // The thermal image lies a little beside the object then, but still on it.
        assertEquals(Severity.CAUTION, scene.target.heat?.severity)
    }

    @Test
    fun showsNoTemperatureOnceTheThermalCameraBroke() {
        // The last thermal image is still fresh, but it says nothing about what is hot now.
        val shot = Shot("cup_300")
        val frame = shot.after(Fusion::forgetThermal)
        assertFalse(frame.hasThermal)
        assertNull(frame.ageThermalS)
        assertTrue(SceneFinder(shot.g.calib).find(frame, null, null, everything, 1.0).scene.heat.isEmpty())
    }

    @Test
    fun takesNameAndFrameFromTheRecognition() {
        val shot = Shot("cup_300")
        val seen = shot.hot.let { Box(it.left - 0.02f, it.top - 0.03f, it.right + 0.02f, it.bottom + 0.02f) }
        val target = shot.marked(everything, thing(Thing.CUP, 0.8f, seen), thing(Thing.BOOK, 0.9f, corner)).scene.target!!
        assertEquals(Thing.CUP, target.thing)
        assertEquals(seen, target.box)
        assertEquals(300.0, target.distanceMm!!.toDouble(), 30.0)
        // Not sure enough of the name: the frame stays, without a name.
        assertNull(shot.marked(everything, thing(Thing.CUP, 0.3f, seen)).scene.target!!.thing)
    }

    @Test
    fun aHandIsNotReachingForItself() {
        val shot = Shot("cup_300")
        assertNull(shot.marked(everything, thing(null, 0.8f, shot.hot, body = true)).scene.target)
    }

    @Test
    fun putsTheTemperatureOnTheObjectItBelongsTo() {
        val shot = Shot("cup_300")
        val scene = shot.marked(everything).scene
        val heat = scene.heat.single()
        println("heat ${heat.severity} ${heat.peakC} in ${heat.box}, truth ${shot.hot}")
        assertEquals(Severity.CAUTION, heat.severity)
        assertEquals(shot.g.temps[shot.g.hot].toDouble(), heat.peakC.toDouble(), 3.0)
        assertEquals(heat, scene.target!!.heat)
        assertTrue("overlap ${heat.box.overlap(shot.hot)}", heat.box.overlap(shot.hot) > 0.75f)
        assertNull(scene.outside)
        // Its outline runs along the object's edges: 32x24 thermal pixels alone would be off by up to 20 pixels.
        val off = heat.outline.toList().chunked(2) { (x, y) ->
            minOf(abs(x - shot.hot.left) * 640, abs(x - shot.hot.right) * 640, abs(y - shot.hot.top) * 480, abs(y - shot.hot.bottom) * 480)
        }.sorted()
        println("outline: ${off[off.size / 2]} px off in the middle, ${off[off.size * 9 / 10]} px for 9 of 10 points")
        assertTrue("typical ${off[off.size / 2]} px", off[off.size / 2] < 4)
    }

    @Test
    fun marksOnlyWhatIsSwitchedOn() {
        val shot = Shot("cup_300")
        val scissors = thing(Thing.SCISSORS, 0.9f, corner, Hazard.SCISSORS)
        fun with(temperature: Boolean, grasp: Boolean, sharp: Boolean) = shot.marked(SceneSettings(temperature, grasp, sharp, levels, 0.5f), scissors)
        with(temperature = false, grasp = true, sharp = true).let {
            assertNull(it.heat)
            assertTrue(it.scene.heat.isEmpty())
            assertNull(it.scene.target!!.heat)
        }
        with(temperature = true, grasp = false, sharp = true).let {
            assertNull(it.scene.target)
            assertEquals(1, it.scene.heat.size)
            assertEquals(Hazard.SCISSORS, it.scene.hazard)
        }
        with(temperature = true, grasp = true, sharp = false).let {
            assertTrue(it.scene.sharp.isEmpty())
            assertNull(it.scene.hazard)
        }
    }

    @Test
    fun aSharpTargetIsMarkedOnce() {
        val shot = Shot("cup_300")
        val scene = shot.marked(everything, thing(Thing.KNIFE, 0.7f, shot.hot, Hazard.BLADE), thing(Thing.SCISSORS, 0.9f, corner, Hazard.SCISSORS)).scene
        assertEquals(Thing.KNIFE, scene.target!!.thing)
        assertEquals(Hazard.BLADE, scene.target!!.hazard)
        assertEquals(listOf(Hazard.SCISSORS), scene.sharp.map { it.hazard })
    }

    @Test
    fun noNameOfASharpThingWithoutItsWarning() {
        // Below the glove's limit nothing warns, so the picture must not say "knife" either.
        val shot = Shot("cup_300")
        val maybe = thing(Thing.KNIFE, 0.6f, shot.hot, Hazard.BLADE)
        fun name(sharp: Boolean) = shot.marked(SceneSettings(temperature = true, grasp = true, sharp, levels, 0.7f), maybe).scene.let { assertNull(it.hazard); it.target!!.thing }
        assertNull(name(sharp = true))
        // With the function switched off it is a name like any other.
        assertEquals(Thing.KNIFE, name(sharp = false))
    }

    @Test
    fun findsTheObjectOnTheTable() {
        // The table's front edge is nearer than anything on it. A can stands in front of the hot cup.
        val shot = Shot("clutter")
        val target = shot.marked(everything).scene.target!!
        val can = (2..<shot.g.temps.size).filter { it != shot.g.hot }.maxOf { target.box.overlap(shot.truth(it)) }
        println("clutter: $target, overlap $can")
        assertTrue("overlap $can", can > 0.5f)
        // The name of something farther away does not pull the frame off the nearest object.
        val scene = shot.marked(everything, thing(Thing.CUP, 0.8f, shot.hot)).scene
        assertEquals(target.box, scene.target!!.box)
        assertNull(scene.target!!.thing)
        assertNull("the heat is on the cup, not on the can", scene.target!!.heat)
        assertFalse(scene.heat.isEmpty())
    }

    @Test
    fun aNameDoesNotBringSomethingFartherAwayToTheFront() {
        // The cup stands behind the can; only the cup is recognised.
        val shot = Shot("clutter")
        val target = shot.marked(everything, thing(Thing.CUP, 0.9f, shot.hot)).scene.target!!
        println("clutter with a named cup: $target")
        assertNull(target.thing)
        assertEquals(230.0, target.distanceMm!!.toDouble(), 25.0)
    }

    @Test
    fun staysOnTheNearestObjectFromPictureToPicture() {
        // The noise differs in every reading: the can's front must never be taken for the table.
        val shot = Shot("clutter")
        val g = shot.g
        val tof = g.ints("tof")
        val near = (1 until tof.size / 64).map { last ->
            val fusion = Fusion(g.calib, g.width, g.height)
            for (i in max(0, last - 2)..last) fusion.pushTof(tof.copyOfRange(i * 64, (i + 1) * 64), i / 15.0)
            fusion.pushThermal(shot.thermal, last / 15.0)
            val frame = fusion.render(shot.gray, last / 15.0)
            SceneFinder(g.calib).find(frame, null, null, everything, 1.0).scene.target?.distanceMm
        }
        println("clutter, reading by reading: $near")
        assertTrue(near.size >= 8)
        for (mm in near) assertEquals(230.0, mm!!.toDouble(), 25.0)
    }

    @Test
    fun anEmptyTableIsNotAnObject() {
        // A hand held over a table with nothing on it, at several heights and angles, upright and turned to the side.
        val shot = Shot("cup_300")
        val c = shot.g.calib
        val noise = java.util.Random(5)
        val framed = ArrayList<String>()
        for (height in listOf(100, 180, 280)) for (pitch in listOf(0, 20, 40, 60)) for (roll in listOf(0, 90)) {
            val p = Math.toRadians(pitch.toDouble())
            val r = Math.toRadians(roll.toDouble())
            val down = doubleArrayOf(sin(r) * cos(p), cos(r) * cos(p), sin(p))
            val fusion = Fusion(c, shot.g.width, shot.g.height)
            repeat(6) { k ->
                fusion.pushTof(IntArray(64) {
                    val x = (it % 8 - c.tof.cx) / c.tof.fx
                    val y = (it / 8 - c.tof.cy) / c.tof.fy
                    val ray = DoubleArray(3).also { d -> Geometry.apply(c.tof.r, x, y, 1.0, d) }
                    val along = (0..2).sumOf { i -> down[i] * ray[i] }
                    val z = if (along <= 0) WALL_MM else min(WALL_MM, (height - (0..2).sumOf { i -> down[i] * c.tof.t[i] }) / along)
                    (z * (if (c.tof.radial) sqrt(x * x + y * y + 1) else 1.0) * (1 + 0.015 * noise.nextGaussian())).toInt()
                }, k / 15.0)
            }
            val picture = ByteArray(shot.g.width * shot.g.height) { (120 + noise.nextInt(16)).toByte() }
            SceneFinder(c).find(fusion.render(picture, 6 / 15.0), null, null, everything, 1.0).scene.target?.let { framed += "$height mm, $pitch degrees, turned $roll: $it" }
        }
        assertTrue(framed.joinToString("\n"), framed.isEmpty())
    }

    @Test
    fun theMarkOfAFeltTemperatureStaysPut() {
        // Evenly hot, with noise: the hottest pixel is another one every time.
        val shot = Shot("cup_600")
        val random = Random(3)
        val places = List(20) {
            val even = FloatArray(768) { i -> if (i % 32 in 7..12 && i / 32 in 7..11) 60f + random.nextFloat() else 25f }
            shot.marked(SceneSettings(temperature = true, grasp = false, sharp = false, levels, 0.5f), thermal = even).scene.heat.first { it.peakC > 60 && it.outline.isEmpty() }.box
        }
        val jump = places.maxOf { it.top } - places.minOf { it.top }
        println("felt mark moves by ${jump * 480} px")
        assertTrue("$jump", jump < 0.01f)
    }

    @Test
    fun pointsToHeatBesideThePicture() {
        val shot = Shot("cup_600")
        fun thermal(columns: IntRange, rows: IntRange, c: Float) = FloatArray(768) { if (it % 32 in columns && it / 32 in rows) c else 25f }
        val left = shot.marked(everything, thermal = thermal(0..2, 10..12, 80f)).scene.outside!!
        assertEquals(Severity.WARNING, left.severity)
        assertEquals(0f, left.x, 1e-4f)
        assertEquals(0.5f, left.y, 0.2f)
        val below = shot.marked(everything, thermal = thermal(15..16, 22..23, 95f)).scene.outside!!
        assertEquals(Severity.CRITICAL, below.severity)
        assertEquals(1f, below.y, 1e-4f)
        // One bad pixel is not an object.
        assertNull(shot.marked(everything, thermal = thermal(0..0, 10..10, 95f)).scene.outside)
        // Without a temperature on the picture itself there is no color to draw, but the place is still marked.
        val felt = shot.marked(everything, thermal = thermal(15..16, 11..12, 80f)).scene.heat
        assertTrue(felt.toString(), felt.any { it.severity == Severity.WARNING && it.peakC == 80f })
    }

    @Test
    fun pointsToTheColdestPlaceBesideThePicture() {
        val rows = 10..12
        val cold = FloatArray(768) { if (it / 32 !in rows) 25f else when (it % 32) { in 0..2 -> -10f; in 29..31 -> 4f; else -> 25f } }
        val outside = Shot("cup_600").marked(everything, thermal = cold).scene.outside!!
        assertEquals(-10f, outside.peakC, 0f)
        assertEquals(0f, outside.x, 1e-4f)
    }

    @Test
    fun somethingHotThatReachesIntoThePictureIsMarkedWhereItIsSeen() {
        // It starts at the cup and goes on beyond the upper edge, where its hottest pixel lies.
        val shot = Shot("cup_600")
        val tall = FloatArray(768) { val row = it / 32; if (it % 32 !in 15..16 || row > 12) 25f else if (row == 0) 85f else if (row < 10) 60f else 75f }
        val scene = shot.marked(everything, thermal = tall).scene
        assertNull(scene.outside)
        assertEquals(1, scene.heat.size)        // no second mark at the picture's edge
        assertEquals(85f, scene.heat[0].peakC, 0f)
        assertEquals(scene.heat[0], scene.target!!.heat)
    }

    @Test
    fun worksWithoutRecognitionAndWithoutThermalImage() {
        val shot = Shot("cup_300")
        val scene = SceneFinder(shot.g.calib).find(shot.frame, null, null, everything, 1.0).scene
        assertNotNull(scene.target)
        assertTrue(scene.sharp.isEmpty())
        assertFalse(scene.heat.isEmpty())       // from the fused picture
    }

    @Test
    fun takesTheLensIntoAccount() {
        // The recognition works on the camera's own picture; near the corners the lens moves things by several pixels.
        val shot = Shot("lens")
        val c = shot.g.calib.camera
        assertTrue(c.distorted)
        SceneFinder.straight(c, 0.5f, 0.5f) { x, y -> assertEquals(0.5f, x, 0.005f); assertEquals(0.5f, y, 0.005f) }
        var moved = 0f
        SceneFinder.straight(c, 0.98f, 0.98f) { x, y -> moved = maxOf(abs(x - 0.98f) * c.width, abs(y - 0.98f) * c.height) }
        println("lens: a corner moves by $moved px")
        assertTrue("$moved px", moved > 3)
    }

    private companion object {
        const val WALL_MM = 1200.0
    }
}
