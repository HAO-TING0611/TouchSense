package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Detection
import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Motor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Control messages on WebSocket 81 and the video on WebSocket 82 (protocol version 1). The spec is
 * `protocol/PROTOCOL.md`; the glove's copy is firmware/sensor/src/core/protocol.h. Everything is little-endian; temperatures are °C x100.
 */
object GloveProtocol {
    const val VERSION = 1

    // From the glove
    const val STATUS = 0x01
    const val TOF_FRAME = 0x02
    const val THERMAL_FRAME = 0x03
    const val EVENT = 0x05
    const val PARAM_VALUE = 0x06
    const val TEST_RESULT = 0x08
    const val HEARTBEAT = 0x41      // from the camera board; also says whether the sensor board is alive

    // From the app
    const val VISION_RESULT = 0x20
    const val PARAM_SET = 0x21
    const val PARAM_GET = 0x22
    const val MODE_SET = 0x23
    const val STREAM_CTRL = 0x25
    const val TEST_RUN = 0x26

    const val P_HOT_WARN = 0x01
    const val P_HOT_STRONG = 0x02
    const val P_COLD = 0x03
    const val P_NEAR = 0x05
    const val P_VISION_MIN = 0x07
    const val P_MOTOR_MASK = 0x08
    const val P_MOTOR_MAX = 0x09
    const val P_BUZZER = 0x0A
    const val P_ALL = 0xFF

    /** The result code of a setting that was stored as asked. */
    const val RES_OK = 0

    const val TEST_ALL = 0x01
    const val TEST_MOTOR = 0x10
    const val TEST_MOTOR_SEQUENCE = 0x11
    const val VERDICT_RUNNING = 0
    const val VERDICT_PASS = 1
    const val VERDICT_FAIL = 2
    const val VERDICT_LOOK = 3       // done, but only a person can tell whether it worked
    const val VERDICT_REJECTED = 5

    /** The firmware takes a near distance of 5-100 cm, but guides the hand only within 80 cm. */
    const val NEAR_MIN_CM = 5
    const val NEAR_MAX_CM = 80

    /** The firmware takes a motor strength of 64-255. It is a step between two voltages, not a duty: Glove::settingDuty in glove.cpp. */
    const val STRENGTH_MIN = 64
    const val STRENGTH_MAX = 255

    private const val HEAD = 4      // type, seq, len (u16)
    private const val STATUS_SIZE = 28
    private const val HEARTBEAT_SIZE = 18
    private const val EVENT_SIZE = 16
    private const val VIDEO_HEAD = 6
    private const val MAX_DETECTIONS = 3
    private const val INVALID_PIXEL = Short.MIN_VALUE

    class Message(val type: Int, val payload: ByteArray)

    data class ParamValue(val id: Int, val result: Int, val value: Int) {
        val known get() = result != 2
        /** Stored as asked, or limited to the allowed range. */
        val accepted get() = result <= 1
    }

    enum class TempLevel { HOT, VERY_HOT, COLD }

    /** A temperature warning on the glove started or ended. [distanceMm]: to the nearest object. */
    data class TempAlert(val level: TempLevel, val on: Boolean, val temp: Int, val distanceMm: Int? = null)

    /** A sharp object came close. [hazard] is null when the glove names one this app does not know. */
    data class SharpAlert(val hazard: Hazard?, val distanceMm: Int?)

    /** One camera picture; [captureMs] is the camera board's clock. */
    class VideoFrame(val id: Short, val captureMs: Int, val jpeg: ByteArray)

    /** [text] is written by the glove, always in Chinese. */
    data class TestResult(val item: Int, val verdict: Int, val value: Int = 0, val text: String = "")

    /** Null when the length field does not match the WebSocket message. */
    fun decode(data: ByteArray): Message? {
        if (data.size < HEAD) return null
        val length = le(data).getShort(2).toInt() and 0xFFFF
        if (length != data.size - HEAD) return null
        return Message(data[0].toInt() and 0xFF, data.copyOfRange(HEAD, data.size))
    }

    fun encode(type: Int, seq: Int, payload: ByteArray): ByteArray =
        le(ByteArray(HEAD + payload.size)).put(type.toByte()).put(seq.toByte()).putShort(payload.size.toShort()).put(payload).array()

    fun paramSet(id: Int, value: Int): ByteArray = le(ByteArray(8)).put(0, id.toByte()).putInt(4, value).array()

    /** The version is byte 0 of STATUS and HEARTBEAT, and stays there in every future version. */
    fun version(payload: ByteArray): Int? = payload.firstOrNull()?.let { it.toInt() and 0xFF }

    // Longer payloads are fine: newer firmware may add fields at the end.
    fun parseStatus(p: ByteArray): GloveStatus? {
        if (p.size < STATUS_SIZE) return null
        fun u8(i: Int) = p[i].toInt() and 0xFF
        return GloveStatus(
            lifecycle = u8(1),
            features = u8(2),
            batteryPercent = u8(5).takeIf { it <= 100 },
            batteryStage = u8(4),
            charging = u8(8) and 0x01 != 0,
            pattern = u8(9),
            streams = u8(11),
            errors = le(p).getInt(12),
            firmware = "${u8(25)}.${u8(26)}.${u8(27)}",
        )
    }

    fun parseHeartbeat(p: ByteArray): CameraBoard? {
        if (p.size < HEARTBEAT_SIZE) return null
        val flags = p[1].toInt()
        return CameraBoard(
            cameraOk = flags and 0x04 != 0, sensorBoardAlive = flags and 0x08 != 0, firmware = "${p[15]}.${p[16]}.${p[17]}",
            fps = p[2].toInt() and 0xFF, rssiDbm = p[3].toInt().takeIf { it < 0 },
        )
    }

    /**
     * Null when the frame has no usable pixels. An unusable pixel takes the value of the nearest usable one in its row: a
     * single broken one, or the four columns at each side that a thermal camera mounted sideways leaves empty.
     * [was] and [distanceMm]: see [Heat].
     */
    fun parseThermal(p: ByteArray, was: Direction = Direction.AHEAD, distanceMm: Int? = null): Heat? {
        if (p.size < Heat.PIXELS * 2) return null
        val frame = ShortArray(Heat.PIXELS)
        le(p).asShortBuffer().get(frame)
        val usable = BooleanArray(Heat.PIXELS) { frame[it] != INVALID_PIXEL }
        val any = usable.indexOf(true)
        if (any < 0) return null
        for (row in 0 until Heat.PIXELS step Heat.WIDTH) {
            val from = (row until row + Heat.WIDTH).filter { usable[it] }
            for (i in row until row + Heat.WIDTH) if (!usable[i]) frame[i] = frame[from.minByOrNull { abs(it - i) } ?: any]
        }
        return Heat(frame, usable, was, distanceMm)
    }

    fun parseDistance(p: ByteArray): IntArray? {
        if (p.size < DistanceFilter.ZONES * 2) return null
        val zones = le(p)
        return IntArray(DistanceFilter.ZONES) { zones.getShort(it * 2).toInt() and 0xFFFF }
    }

    /** Null for every event that is not about a hot or cold object. */
    fun parseTempAlert(p: ByteArray): TempAlert? {
        if (p.size < EVENT_SIZE) return null
        val on = when (p[4].toInt()) { 1 -> true; 2 -> false; else -> return null }       // EVT_ALERT_ON / OFF
        val level = when (p[5].toInt()) {                                                 // ALERT_...
            2 -> TempLevel.HOT
            3 -> TempLevel.VERY_HOT
            4 -> TempLevel.COLD
            else -> return null
        }
        return TempAlert(level, on, le(p).getShort(8).toInt(), eventDistance(p))
    }

    /** Null for every event that is not the start of a sharp-object warning. */
    fun parseSharpAlert(p: ByteArray): SharpAlert? {
        if (p.size < EVENT_SIZE || p[4].toInt() != 1 || p[5].toInt() != 1) return null    // EVT_ALERT_ON, ALERT_SHARP
        return SharpAlert(Hazard.fromCode(p[6].toInt()), eventDistance(p))
    }

    /** How far away the nearest object was when the glove began or ended a warning; null when it did not know. */
    private fun eventDistance(p: ByteArray): Int? = (le(p).getShort(10).toInt() and 0xFFFF).takeIf { it in 1 until 0xFFFF }

    /** A message on WebSocket 82; it has no type or length field. */
    fun parseVideo(data: ByteArray): VideoFrame? =
        if (data.size <= VIDEO_HEAD) null
        else VideoFrame(le(data).getShort(0), le(data).getInt(2), data.copyOfRange(VIDEO_HEAD, data.size))

    /** What was seen in [frame] ([sharp] is sorted, surest first), [ms] after it arrived. At most 3 objects fit. */
    fun visionResult(frame: VideoFrame, ms: Int, sharp: List<Detection>): ByteArray {
        fun byte(v: Float) = (v * 255).roundToInt().coerceIn(0, 255).toByte()
        val sent = sharp.take(MAX_DETECTIONS)
        val out = le(ByteArray(9 + 6 * sent.size))
        out.putShort(frame.id).putShort(ms.coerceIn(0, 0xFFFF).toShort()).putInt(frame.captureMs).put(sent.size.toByte())
        for (d in sent) with(d.box) {
            out.put(d.hazard.code.toByte()).put(byte(d.confidence))
            out.put(byte((left + right) / 2)).put(byte((top + bottom) / 2)).put(byte(right - left)).put(byte(bottom - top))
        }
        return out.array()
    }

    fun parseParam(p: ByteArray): ParamValue? {
        if (p.size < 8) return null
        val id = p[0].toInt() and 0xFF
        val value = le(p).getInt(4)
        // Older firmware still counts two motors that the glove does not have any more.
        return ParamValue(id, p[1].toInt() and 0xFF, if (id == P_MOTOR_MASK) value and Motor.ALL else value)
    }

    fun parseTestResult(p: ByteArray): TestResult? =
        if (p.size < 4) null
        else TestResult(p[0].toInt() and 0xFF, p[1].toInt() and 0xFF, le(p).getShort(2).toInt() and 0xFFFF, String(p, 4, p.size - 4, Charsets.UTF_8))

    private fun le(bytes: ByteArray) = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
}
