package edu.saihs.touchsense.fusion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

class FusionCalibTest {
    private val bundled = File("src/main/assets/fusion_calib.json").readText()

    @Test
    fun readsTheBundledFile() {
        // The camera is measured, the other two still have their design values.
        val c = FusionCalib.parse(bundled)
        assertTrue(c.nominal)
        assertFalse(c.camera.nominal)
        assertEquals(640, c.camera.width)
        assertEquals(500.0, c.camera.fx, 5.0)
        assertTrue(c.camera.distorted)
        assertEquals(listOf(-41.42, -0.76, 0.0), c.tof.t.toList())
        assertEquals(listOf(-41.42, 14.24, 0.0), c.thermal.t.toList())
        assertTrue(c.thermal.equidistant)
        // The firmware turns the thermal image by 90 degrees (THERMAL_TURNED): the columns are the sensor's rows.
        assertEquals(24 / Math.toRadians(75.0), c.thermal.fx, 1e-12)
        assertEquals(32 / Math.toRadians(110.0), c.thermal.fy, 1e-12)
        assertEquals(4 / Math.tan(Math.toRadians(22.5)), c.tof.fx, 1e-12)
        assertEquals(0.0, c.latency("thermal"), 0.0)
    }

    @Test
    fun readsWhatThePcToolsWrite() {
        // The synthetic scenes carry the calibration as calib.py writes it, with the delays filled in.
        val c = Golden("pan8").calib
        assertEquals(0.15, c.latency("thermal"), 0.0)
        assertEquals(0.04, c.latency("tof"), 0.0)
        assertEquals(0.10, c.latency("rgb"), 0.0)
        assertEquals(0.0, c.latency("something else"), 0.0)
    }

    @Test
    fun scalesTheCameraToAnotherSize() {
        val k = Golden("pan8").calib.camera.intrinsics(80, 60)
        assertEquals(554.26 / 8, k[0], 1e-12)
        assertEquals(39.5, k[2], 1e-12)     // the middle of 80 pixels
        assertEquals(29.5, k[3], 1e-12)
    }

    @Test
    fun refusesAnotherVersion() {
        val e = assertThrows(IllegalArgumentException::class.java) { FusionCalib.parse(bundled.replaceFirst("\"version\": 1", "\"version\": 2")) }
        assertTrue(e.message, e.message!!.contains("version"))
    }

    @Test
    fun refusesWhatIsNotACalibration() {
        for (text in listOf("", "{}", "[1, 2]", "{\"version\": 1}", bundled.dropLast(20), bundled.replace("equidistant", "fisheye"), bundled.replace("\"fx\"", "\"f\""))) {
            assertThrows(text.take(30), IllegalArgumentException::class.java) { FusionCalib.parse(text) }
        }
    }

    @Test
    fun readsJson() {
        val v = MiniJson.parse(""" {"a": [1, -2.5e1, true, null, "x\"\u0041\n"], "b": {}, "c": []} """) as Map<*, *>
        assertEquals(listOf(1.0, -25.0, true, null, "x\"A\n"), v["a"])
        assertEquals(emptyMap<String, Any?>(), v["b"])
        assertEquals(emptyList<Any?>(), v["c"])
    }

    @Test
    fun distortsLikeOpenCv() {
        val g = Golden("lens")
        val (fx, fy, cx, cy) = g.calib.camera.intrinsics(g.width, g.height)
        val out = DoubleArray(2)
        for (sample in g.meta["distortion"] as List<*>) {
            val (x, y, u, v) = (sample as List<*>).map { it as Double }
            Geometry.distort(g.calib.camera.dist, (x - cx) / fx, (y - cy) / fy, out)
            assertEquals("x of ($x, $y)", u, fx * out[0] + cx, 1e-6)
            assertEquals("y of ($x, $y)", v, fy * out[1] + cy, 1e-6)
        }
    }

    @Test
    fun findsWhereADistortedPointBelongs() {
        val dist = Golden("lens").calib.camera.dist
        val p = DoubleArray(2)
        for (x in listOf(-0.6, -0.2, 0.0, 0.35, 0.6)) for (y in listOf(-0.45, 0.0, 0.4)) {
            Geometry.distort(dist, x, y, p)
            Geometry.straighten(dist, p[0], p[1], p)
            assertEquals(x, p[0], 1e-6)
            assertEquals(y, p[1], 1e-6)
        }
    }

    @Test
    fun takesTheDistortionOutOfAPicture() {
        // A picture of smooth stripes as the lens would deliver it, built by asking for every camera pixel where its
        // ray really points; straightened, it must be the stripes again.
        val camera = Golden("lens").calib.camera
        val w = 160
        val h = 120
        val (fx, fy, cx, cy) = camera.intrinsics(w, h)
        fun stripes(x: Double, y: Double) = 128 + 100 * Math.sin(x * 0.11) * Math.cos(y * 0.07)
        val p = DoubleArray(2)
        val seen = ByteArray(w * h) { i ->
            // Invert the lens model by repeated correction.
            val xd = (i % w - cx) / fx
            val yd = (i / w - cy) / fy
            var x = xd
            var y = yd
            repeat(30) {
                Geometry.distort(camera.dist, x, y, p)
                x += xd - p[0]
                y += yd - p[1]
            }
            stripes(fx * x + cx, fy * y + cy).toInt().toByte()
        }
        val straight = Images.Undistort(camera, w, h).apply(seen)
        var worst = 0
        for (y in 10 until h - 10) for (x in 10 until w - 10) {
            worst = maxOf(worst, abs((straight[y * w + x].toInt() and 0xFF) - stripes(x.toDouble(), y.toDouble()).toInt()))
        }
        assertTrue("off by $worst levels", worst <= 3)
    }
}
