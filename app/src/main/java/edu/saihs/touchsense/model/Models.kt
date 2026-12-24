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

/** Which half of the view (and which motor) an alert came from. Bit 0 = left, bit 1 = right. */
enum class Side(val bits: Int, @param:StringRes val labelRes: Int) {
    LEFT(1, R.string.side_left),
    RIGHT(2, R.string.side_right),
    BOTH(3, R.string.side_both);

    companion object {
        fun fromBits(bits: Int): Side? = entries.firstOrNull { it.bits == (bits and 3) }
    }
}

/** Where the nearest object is, as the wearer sees it. */
enum class Direction(@param:StringRes val labelRes: Int) {
    LEFT(R.string.direction_left),
    AHEAD(R.string.direction_ahead),
    RIGHT(R.string.direction_right),
}

/** The glove functions that can be switched on Home. */
enum class GloveFunction { TEMPERATURE, GRASP, SHARP }

/**
 * The vibration motors; [bit] is the glove's motor number minus one. Seen on the back of a right hand. A glove with four
 * of them has no [WRIST_LEFT] and [WRIST_RIGHT]; the others sit left, in front, right and towards the wrist.
 */
enum class Motor(val bit: Int) {
    WRIST_LEFT(0), WRIST_MIDDLE(1), WRIST_RIGHT(2), FINGER_LEFT(3), FINGER_MIDDLE(4), FINGER_RIGHT(5);

    val mask get() = 1 shl bit

    companion object {
        val FINGERS = listOf(FINGER_LEFT, FINGER_MIDDLE, FINGER_RIGHT)
        val WRIST = listOf(WRIST_LEFT, WRIST_MIDDLE, WRIST_RIGHT)

        /** All motors of a glove with six, and of one with four, as masks. */
        const val SIX = 0x3F
        const val FOUR = 0x3A

        /**
         * The glove does not tell how many motors it has, only which ones are switched on: with four, those two at the
         * wrist are off. One with six looks the same when its wearer switches them off, and then acts the same.
         */
        fun isFour(enabled: Int) = enabled != 0 && enabled and (SIX xor FOUR) == 0

        /** The motors the glove has, switched on or not. */
        fun fitted(enabled: Int) = if (isFour(enabled)) FOUR else SIX

        /** The motors that really run for [motors]: with four of them, the left and right one also take over for the wrist, as in the glove. */
        fun running(motors: Int, enabled: Int): Int {
            if (!isFour(enabled)) return motors
            val left = if (motors and WRIST_LEFT.mask != 0) FINGER_LEFT.mask else 0
            val right = if (motors and WRIST_RIGHT.mask != 0) FINGER_RIGHT.mask else 0
            return (motors or left or right) and enabled
        }
    }
}

/** Live device status, put together from the glove's messages. */
data class DeviceStatus(
    val batteryPercent: Int?,          // null = unknown / no battery
    val charging: Boolean,
    val sensorOk: Boolean,             // the thermal camera
    val thermalOff: Boolean,           // the glove switched the thermal camera off: low battery
    val distanceOk: Boolean,
    val cameraOk: Boolean,
    val cameraOff: Boolean,            // the glove switched the camera off: low battery
    val displayOk: Boolean,
    val fuelGaugeOk: Boolean,
    val pattern: Int,                  // what the motors are playing right now
    val vibrating: Boolean,            // all motors are warning about a danger
    val peakLeftC: Float,
    val peakRightC: Float,
    val coldestC: Float,
    val triggerC: Float,
    val warningC: Float,
    val criticalC: Float,
    val coldC: Float,                  // warns at this temperature and below
    val hotLeft: Int,
    val hotRight: Int,
    val nearCm: Int,                   // closer than this counts as near
    val motors: Int,                   // Motor masks that are switched on
    val motorStrength: Int,            // upper limit, see GloveProtocol.STRENGTH_MAX
    val buzzer: Boolean,
    val sensorFirmware: String,
    val cameraFirmware: String?,
    val cameraFps: Int = 0,            // pictures it sends per second
) {
    val hottestC get() = maxOf(peakLeftC, peakRightC)
    val motorCount get() = Integer.bitCount(motors)
    /** How many the glove has, also those that are switched off. */
    val motorsFitted get() = Integer.bitCount(Motor.fitted(motors))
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
    /** 32x24 frame in °C x100, row-major. Null until it has been fetched over Wi-Fi. */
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
