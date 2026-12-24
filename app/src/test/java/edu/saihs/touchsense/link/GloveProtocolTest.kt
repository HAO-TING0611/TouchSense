package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.vision.Box
import edu.saihs.touchsense.vision.Detection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bytes are the test vectors in ESP_AP_Guider/protocol/vectors, without the UART start marker and CRC. */
class GloveProtocolTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    private val status = hex(
        "01 2A 1C 00 01 03 07 01 00 57 AC 0F 04 01 03 03 00 00 00 00 40 E2 01 00 02 00 01 00 BE 00 01 00",
    )
    private val heartbeat = hex("41 90 12 00 01 0F 0A CC E2 D4 01 00 00 00 00 00 01 0C 0A 00 01 00")

    @Test
    fun parsesStatusVector() {
        val m = GloveProtocol.decode(status)!!
        assertEquals(GloveProtocol.STATUS, m.type)
        assertEquals(1, GloveProtocol.version(m.payload))
        val s = GloveProtocol.parseStatus(m.payload)!!
        assertEquals(3, s.lifecycle)
        assertEquals(7, s.features)
        assertEquals(87, s.batteryPercent)
        assertFalse(s.charging)
        assertEquals(1, s.pattern)
        assertEquals(0, s.errors)
        assertEquals("0.1.0", s.firmware)
        assertEquals(0, s.batteryStage)
    }

    @Test
    fun parsesHeartbeatVector() {
        val b = GloveProtocol.parseHeartbeat(GloveProtocol.decode(heartbeat)!!.payload)!!
        assertEquals(10, b.fps)
        assertEquals(-52, b.rssiDbm)
        assertTrue(b.cameraOk)
        assertTrue(b.sensorBoardAlive)
        assertEquals("0.1.0", b.firmware)
    }

    @Test
    fun unknownBatteryIsNull() {
        val p = GloveProtocol.decode(status)!!.payload
        p[5] = 0xFF.toByte(); p[6] = 0; p[7] = 0
        val s = GloveProtocol.parseStatus(p)!!
        assertNull(s.batteryPercent)
    }

    @Test
    fun dropsWrongLengthAndAcceptsExtraFields() {
        assertNull(GloveProtocol.decode(status.copyOf(status.size - 1)))
        assertNull(GloveProtocol.decode(ByteArray(3)))
        assertNull(GloveProtocol.parseStatus(ByteArray(27)))
        assertNull(GloveProtocol.parseHeartbeat(ByteArray(17)))
        val p = GloveProtocol.decode(status)!!.payload
        assertEquals(GloveProtocol.parseStatus(p), GloveProtocol.parseStatus(p + byteArrayOf(9, 9)))
    }

    @Test
    fun encodesHeader() {
        assertArrayEquals(hex("23 FF 01 00 03"), GloveProtocol.encode(GloveProtocol.MODE_SET, 255, byteArrayOf(3)))
    }

    @Test
    fun readsTemperatureAlertsOnly() {
        // EVT_ALERT_ON, ALERT_HOT_STRONG, 62.34 °C
        val p = ByteArray(16).also { it[4] = 1; it[5] = 3; it[8] = 0x5A; it[9] = 0x18 }
        assertEquals(GloveProtocol.TempAlert(GloveProtocol.TempLevel.VERY_HOT, on = true, temp = 6234), GloveProtocol.parseTempAlert(p))
        val cold = p.copyOf().also { it[4] = 2; it[5] = 4; it[8] = 0xDA.toByte(); it[9] = 0xFD.toByte() }     // ALERT_COLD ends at -5.50 °C
        assertEquals(GloveProtocol.TempAlert(GloveProtocol.TempLevel.COLD, on = false, temp = -550), GloveProtocol.parseTempAlert(cold))
        assertNull(GloveProtocol.parseTempAlert(p.copyOf().also { it[5] = 1 }))      // sharp object
        assertNull(GloveProtocol.parseTempAlert(p.copyOf().also { it[4] = 3 }))      // mode change
    }

    @Test
    fun readsSharpAlerts() {
        val p = hex("00 00 00 00 01 01 04 20 00 00 78 00 D2 04 00 00")
        assertEquals(GloveProtocol.SharpAlert(Hazard.SCISSORS, 120), GloveProtocol.parseSharpAlert(p))
        assertNull(GloveProtocol.parseSharpAlert(p.clone().also { it[4] = 2 }))                     // it ended
        assertNull(GloveProtocol.parseSharpAlert(p.clone().also { it[5] = 2 }))                     // it is about heat
        assertEquals(GloveProtocol.SharpAlert(null, null), GloveProtocol.parseSharpAlert(p.clone().also { it[6] = 9; it[10] = 0 }))
    }

    /** The two VISION_RESULT examples and the video example of PROTOCOL.md. */
    @Test
    fun readsVideoAndWritesVisionResults() {
        val frame = GloveProtocol.parseVideo(hex("D2 04 06 12 0F 00 FF D8 FF D9"))!!
        assertArrayEquals(hex("FF D8 FF D9"), frame.jpeg)
        fun box(x: Int, y: Int, w: Int, h: Int) = Box((x - w / 2f) / 255, (y - h / 2f) / 255, (x + w / 2f) / 255, (y + h / 2f) / 255)
        val sharp = listOf(Detection(Hazard.BLADE, 230 / 255f, box(128, 140, 60, 22)), Detection(Hazard.SCISSORS, 141 / 255f, box(40, 200, 50, 48)))
        assertArrayEquals(hex("D2 04 17 00 06 12 0F 00 02 01 E6 80 8C 3C 16 04 8D 28 C8 32 30"), GloveProtocol.visionResult(frame, 23, sharp))
        val next = GloveProtocol.VideoFrame(1235, 987754, ByteArray(0))
        assertArrayEquals(hex("D3 04 15 00 6A 12 0F 00 00"), GloveProtocol.visionResult(next, 21, emptyList()))
        assertEquals(27, GloveProtocol.visionResult(frame, 99_999, sharp + sharp).size)              // at most three
        assertNull(GloveProtocol.parseVideo(ByteArray(6)))
    }

    @Test
    fun readsTestResults() {
        val r = GloveProtocol.parseTestResult(byteArrayOf(6, 1, 0xF0.toByte(), 0x0F) + "4.08 V、87%".toByteArray())!!
        assertEquals(GloveProtocol.TestResult(6, GloveProtocol.VERDICT_PASS, 4080, "4.08 V、87%"), r)
        assertNull(GloveProtocol.parseTestResult(ByteArray(3)))
    }

    @Test
    fun fillsUnusablePixels() {
        val p = ByteArray(1536) { if (it % 2 == 0) 0 else 0x0A }                      // 25.60 °C everywhere
        p[10] = 0; p[11] = 0x80.toByte()
        assertEquals(2560, GloveProtocol.parseThermal(p)!!.frame[5].toInt())
        assertNull(GloveProtocol.parseThermal(ByteArray(1536) { if (it % 2 == 0) 0 else 0x80.toByte() }))
    }

    /** The turned thermal image is narrower than the frame: columns 0-3 and 28-31 have no reading. */
    @Test
    fun fillsTheSidesOfATurnedThermalImageFromTheSameRow() {
        // Every row 1 °C warmer than the one above, and the right half 20 °C warmer than the left.
        val p = ByteBuffer.allocate(1536).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until 768) p.putShort(if (i % 32 in 4..27) (2000 + i / 32 * 100 + if (i % 32 < 16) 0 else 2000).toShort() else Short.MIN_VALUE)
        val heat = GloveProtocol.parseThermal(p.array())!!
        assertEquals(2500, heat.frame[5 * 32].toInt())
        assertEquals(4500, heat.frame[5 * 32 + 31].toInt())
        assertEquals(4300, heat.peakLeft)           // nothing from the warm half gets into the left one
        assertEquals(6300, heat.peakRight)
        // The fused picture gets no invented readings.
        val c = heat.celsius()
        assertTrue(c[5 * 32].isNaN() && c[5 * 32 + 31].isNaN())
        assertEquals(25f, c[5 * 32 + 4], 0f)
    }
}
