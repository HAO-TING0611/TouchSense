package edu.saihs.touchsense.ui.components

import edu.saihs.touchsense.link.Heat
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import kotlin.math.exp
import kotlin.math.roundToInt

/** Fake data for Compose previews. */
object SampleData {
    private val now = System.currentTimeMillis()
    private const val HOUR = 3_600_000L

    /** 32x24 frame (°C x100) with a warm blob, roughly like the Figma heat-vision card. */
    val frame: ShortArray = ShortArray(Heat.PIXELS) { i ->
        val x = i % Heat.WIDTH
        val y = i / Heat.WIDTH
        val d1 = (x - 9.0) * (x - 9.0) + (y - 10.0) * (y - 10.0)
        val d2 = (x - 16.0) * (x - 16.0) + (y - 6.0) * (y - 6.0)
        val t = 22 + 70 * exp(-d1 / 40.0) + 50 * exp(-d2 / 25.0) - if (x > 22) 6 else 0
        (t * 100).roundToInt().toShort()
    }

    val status = DeviceStatus(
        batteryPercent = 75, charging = false, sensorOk = true, distanceOk = true, cameraOk = true, cameraOff = false, displayOk = true, fuelGaugeOk = true,
        pattern = 1, peakLeftC = 34f, peakRightC = 28f, coldestC = 21f, hotSide = Direction.LEFT,
        triggerC = 50f, warningC = 60f, criticalC = 90f, coldC = 5f, hotLeft = 0, hotRight = 0,
        nearCm = 15, motors = Motor.ALL, motorStrength = 255, buzzer = true, sensorFirmware = "0.2.0", cameraFirmware = "0.2.0", cameraFps = 9,
    )

    val alerts = listOf(
        Alert(1, Severity.CRITICAL, Side.LEFT, 100f, now - 26 * HOUR, frame),
        Alert(2, Severity.WARNING, Side.RIGHT, 78f, now - 27 * HOUR),
        Alert(3, Severity.SHARP, Side.BOTH, 0f, now - 28 * HOUR, hazard = Hazard.SCISSORS, distanceMm = 120),
        Alert(4, Severity.CAUTION, Side.LEFT, 53f, now - 29 * HOUR),
        Alert(5, Severity.CAUTION, Side.RIGHT, 52f, now - 52 * HOUR),
    )
}
