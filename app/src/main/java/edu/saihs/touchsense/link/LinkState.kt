package edu.saihs.touchsense.link

/** The glove's own state, 5 times a second (STATUS message). */
data class GloveStatus(
    val lifecycle: Int,                // LC_TEST, or something the app has no use for
    val features: Int,                 // Feature bits
    val batteryPercent: Int?,          // null = unknown
    val batteryStage: Int,             // 0 = normal; the glove switches parts off step by step below 20 %
    val charging: Boolean,
    val pattern: Int,                  // what the motors are playing right now
    val streams: Int,                  // STREAM_ bits that are switched on
    val errors: Int,                   // ERR_ bits
    val firmware: String,
) {
    fun has(error: Int) = errors and error != 0

    companion object {
        /** Somebody tests the glove with a computer: until that ends, it warns about nothing. */
        const val LC_TEST = 6
        const val PAT_DANGER = 0x20
        const val ERR_TOF = 0x01
        const val ERR_THERMAL = 0x02
        const val ERR_FUEL_GAUGE = 0x08
        const val ERR_OLED = 0x10
        /** No recognition result for half a second: the glove can't warn about sharp objects. */
        const val ERR_VISION_STALE = 0x80
        const val STREAM_TOF = 0x01
        const val STREAM_THERMAL = 0x02
        /** From this stage (below 20 %) the glove switches its camera and its Wi-Fi off after 2 seconds. */
        const val STAGE_NO_CAMERA = 1
    }
}

/** The camera board (XIAO), which also runs the Wi-Fi link. */
data class CameraBoard(
    val cameraOk: Boolean,
    /** False when the sensor board (DevKit) stopped answering over the cable. */
    val sensorBoardAlive: Boolean,
    val firmware: String,
    /** Pictures it sends per second. */
    val fps: Int = 0,
    /** How strongly it receives the phone; null when it doesn't know. */
    val rssiDbm: Int? = null,
)

/** Everything known through the control connection, except the thermal image; empty while it is closed. */
data class LinkState(
    /** Connected, and the glove has sent something. */
    val open: Boolean = false,
    /** The glove speaks another protocol version: nothing it sends is used. */
    val incompatible: Boolean = false,
    val glove: GloveStatus? = null,
    val camera: CameraBoard? = null,
    /** The glove's settings by parameter id ([GloveProtocol] `P_...`); filled in just after connecting. */
    val params: Map<Int, Int> = emptyMap(),
    /** No thermal image for 2 seconds although the app asked for it. */
    val thermalLate: Boolean = false,
) {
    /** The glove switched its camera off to save the battery. */
    val cameraOff get() = glove != null && glove.batteryStage >= GloveStatus.STAGE_NO_CAMERA
    /** The thermal camera does not work, so the glove can't warn about heat or cold. */
    val thermalBroken get() = thermalLate || glove?.has(GloveStatus.ERR_THERMAL) == true

    /** What keeps the glove from doing its work, the most important first. */
    val problem: LinkProblem?
        get() = when {
            incompatible -> LinkProblem.INCOMPATIBLE
            camera?.sensorBoardAlive == false -> LinkProblem.NO_SENSOR_BOARD
            glove?.lifecycle == GloveStatus.LC_TEST -> LinkProblem.TESTING
            thermalBroken -> LinkProblem.NO_THERMAL
            else -> null
        }
}
