package edu.saihs.touchsense.model

import androidx.annotation.StringRes
import edu.saihs.touchsense.R

enum class Severity(val code: Int, @param:StringRes val labelRes: Int) {
    CAUTION(0, R.string.severity_caution),
    WARNING(1, R.string.severity_warning),
    CRITICAL(2, R.string.severity_critical),
    /** Not part of the heat ramp: something is colder than the cold level. */
    COLD(3, R.string.severity_cold),
    /** Not about temperature at all: something sharp is close. */
    SHARP(4, R.string.severity_sharp);

    /** Part of the heat ramp. */
    val isHeat get() = this <= CRITICAL

    companion object {
        fun fromCode(code: Int): Severity? = entries.firstOrNull { it.code == code }
    }
}

/** The kinds of sharp objects; [code] is the glove's number for them. */
enum class Hazard(val code: Int, @param:StringRes val labelRes: Int) {
    BLADE(1, R.string.hazard_blade),
    POINT(2, R.string.hazard_point),
    SHARD(3, R.string.hazard_shard),
    SCISSORS(4, R.string.hazard_scissors);

    companion object {
        fun fromCode(code: Int): Hazard? = entries.firstOrNull { it.code == code }
    }
}

/** Whether the glove can warn about sharp objects right now, and why not. */
enum class SharpState { STARTING, WATCHING, TOO_DARK, NO_VIDEO, LATE, LOW_BATTERY, BROKEN }

/** The sharp-object recognition while it is switched on; [seen] is what it sees now. */
data class SharpStatus(val state: SharpState, val seen: Hazard? = null)

/** Where the thing was that an alert is about, seen from the hand. Bit 0 = left, bit 1 = right. */
enum class Side(val bits: Int, @param:StringRes val labelRes: Int) {
    AHEAD(0, R.string.direction_ahead),
    LEFT(1, R.string.side_left),
    RIGHT(2, R.string.side_right),
    /** Only in entries from older versions, which went by the two halves of the picture, and for sharp objects: the glove tells no side for them. */
    BOTH(3, R.string.side_both);

    companion object {
        fun fromBits(bits: Int): Side = entries.first { it.bits == (bits and 3) }

        fun of(direction: Direction): Side = when (direction) { Direction.LEFT -> LEFT; Direction.AHEAD -> AHEAD; Direction.RIGHT -> RIGHT }
    }
}

/** Where the nearest object is, as the wearer sees it. */
enum class Direction(@param:StringRes val labelRes: Int) {
    LEFT(R.string.direction_left),
    AHEAD(R.string.direction_ahead),
    RIGHT(R.string.direction_right),
}

/** The three independent feature switches (bits of STATUS `info_mode`). All are on after the glove starts. */
object Feature {
    const val SHARP = 0x01
    const val THERMAL = 0x02
    const val GRASP = 0x04
}

/** The glove functions that can be switched on Home; [feature] is the glove's switch for it. */
enum class GloveFunction(val feature: Int) { TEMPERATURE(Feature.THERMAL), GRASP(Feature.GRASP), SHARP(Feature.SHARP) }

/**
 * The four vibration motors, as they sit on the back of a right hand; [BACK] is the one towards the wrist. [bit] is the
 * glove's motor number (ERM2, 4, 5, 6) minus one: ERM1 and ERM3 do not exist any more.
 */
enum class Motor(val bit: Int, @param:StringRes val labelRes: Int) {
    LEFT(3, R.string.place_left), FRONT(4, R.string.place_front), RIGHT(5, R.string.place_right), BACK(1, R.string.place_back);

    val mask get() = 1 shl bit

    companion object {
        /** The masks of all four together. */
        const val ALL = 0x3A

        /**
         * The motors that really run for [motors], by the rule of Glove::feedback in firmware/sensor/src/core/glove.cpp:
         * for a [BACK] that is off, the left and the right one run together.
         */
        fun running(motors: Int, enabled: Int): Int {
            val run = if (motors and BACK.mask and enabled.inv() != 0) motors or LEFT.mask or RIGHT.mask else motors
            return run and enabled
        }
    }
}

/** Live device status, put together from the glove's messages. */
data class DeviceStatus(
    val batteryPercent: Int?,          // null = unknown / no battery
    val charging: Boolean,
    val sensorOk: Boolean,             // the thermal camera
    val distanceOk: Boolean,
    val cameraOk: Boolean,
    val cameraOff: Boolean,            // the glove switched the camera off: low battery
    val displayOk: Boolean,
    val fuelGaugeOk: Boolean,
    val pattern: Int,                  // what the motors are playing right now
    val peakLeftC: Float,
    val peakRightC: Float,
    val coldestC: Float,
    val hotSide: Direction,            // where the glove feels the hottest spot
    val triggerC: Float,
    val warningC: Float,
    val criticalC: Float,
    val coldC: Float,                  // warns at this temperature and below
    val hotLeft: Int,
    val hotRight: Int,
    val nearCm: Int,                   // closer than this counts as near
    val motors: Int,                   // Motor masks that are switched on
    val motorStrength: Int,            // see GloveProtocol.STRENGTH_MAX
    val buzzer: Boolean,
    val sensorFirmware: String,
    val cameraFirmware: String?,
    val cameraFps: Int = 0,            // pictures it sends per second
) {
    val hottestC get() = maxOf(peakLeftC, peakRightC)
    val levels get() = HeatLevels(triggerC, warningC, criticalC, coldC)
    val motorCount get() = Integer.bitCount(motors)
    val strengthPercent get() = Math.round(motorStrength * 100f / 255)
}

/** One alert as shown in the app. */
data class Alert(
    val id: Long,
    val severity: Severity,
    val side: Side,
    /** The hottest spot, or the coldest one for [Severity.COLD]; means nothing for [Severity.SHARP]. */
    val maxTempC: Float,
    val timestampMillis: Long,
    /** 32x24 thermal image of that moment in °C x100, row-major; null for sharp objects and in lists. */
    val snapshot: ShortArray? = null,
    /** Only for [Severity.SHARP]: what it is and how far away, if known. */
    val hazard: Hazard? = null,
    val distanceMm: Int? = null,
) {
    override fun equals(other: Any?): Boolean =
        other is Alert && id == other.id && severity == other.severity && side == other.side &&
            maxTempC == other.maxTempC && timestampMillis == other.timestampMillis && hazard == other.hazard && distanceMm == other.distanceMm &&
            snapshot.contentEquals(other.snapshot)

    override fun hashCode(): Int = id.hashCode()
}
