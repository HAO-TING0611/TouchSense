package edu.saihs.touchsense.ui.developer

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.link.DistanceFilter
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.ui.components.BackLine
import edu.saihs.touchsense.ui.components.CardPage
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.InfoRow
import edu.saihs.touchsense.ui.components.MainButton
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.Number
import edu.saihs.touchsense.ui.components.PartLook
import edu.saihs.touchsense.ui.components.PlainIconButton
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.TitleAndText
import edu.saihs.touchsense.ui.components.TwoNumbers
import edu.saihs.touchsense.ui.detail.HeatVision
import edu.saihs.touchsense.ui.glove.CheckStep
import edu.saihs.touchsense.ui.glove.GloveCheck
import edu.saihs.touchsense.ui.glove.Part
import edu.saihs.touchsense.ui.glove.pieces
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.Round
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow

/** Something to know before there is anything to show. */
@Composable
private fun Message(text: String) = InfoCard { InfoRow { Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium) } }

/** A card of its own for a small table, with a title. */
@Composable
private fun Table(title: String, vararg rows: Pair<String, String>) = InfoCard {
    InfoRow {
        Column(Modifier.weight(1f).padding(vertical = 4.dp), Arrangement.spacedBy(5.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            for ((key, value) in rows) Row(Modifier.semantics(mergeDescendants = true) {}) {
                Text(key, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
            }
        }
    }
}

// ---------------------------------------------------------------- Sensor view

@Composable
fun SensorViewScreen(state: SensorViewState, onTogglePause: () -> Unit, onBack: () -> Unit, contentPadding: PaddingValues = PaddingValues()) {
    val linked = state.linked
    CardPage(
        contentPadding,
        top = {
            BackLine(stringResource(R.string.sensor_view), onBack) {
                if (linked) PlainIconButton(if (state.paused) Signs.play else Signs.pause, stringResource(if (state.paused) R.string.resume else R.string.pause), onTogglePause)
            }
        },
        main = {
            val frame = state.frame
            // The last image stays through a gap, but not when it is known why no other one comes.
            if (frame == null || state.problem != null && state.cameMs == 0L) Message(stringResource(whyNoImage(linked, state.problem)))
            else MainCard {
                HeatVision(frame)
                Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 14.dp), Arrangement.spacedBy(8.dp)) {
                    Stat(R.string.stat_min, state.minC)
                    Stat(R.string.stat_max, state.maxC)
                    Stat(R.string.stat_avg, state.avgC)
                    Stat(R.string.stat_center, state.centerC)
                }
                Text(
                    if (state.paused) stringResource(R.string.paused) else stringResource(R.string.fps, state.fps), Modifier.padding(start = 22.dp, bottom = 16.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        more = { if (linked) DistanceGrid(state.distance) },
    )
}

@Composable
private fun RowScope.Stat(label: Int, celsius: Float) = Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
    Text(stringResource(R.string.temp_1, celsius), style = MaterialTheme.typography.titleMedium, maxLines = 1)
    Text(stringResource(label), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
}

/** The distance sensor's 8x8 zones in cm; the stronger the color, the closer. */
@Composable
private fun DistanceGrid(distance: Distance?) = InfoCard {
    val c = MaterialTheme.colorScheme
    InfoRow {
        Column(Modifier.weight(1f).padding(vertical = 4.dp), Arrangement.spacedBy(3.dp)) {
            Text(stringResource(R.string.distance_zones), Modifier.padding(bottom = 5.dp), style = MaterialTheme.typography.titleSmall)
            if (distance == null) Text(stringResource(R.string.distance_no_data), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            else distance.zones.toList().chunked(DistanceFilter.WIDTH).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    row.forEach { mm ->
                        val near = if (mm == 0) 0f else (1f - mm / 1000f).coerceIn(0f, 1f)
                        Box(Modifier.weight(1f).height(30.dp).background(lerp(c.surfaceContainer, c.primary, near), RoundedCornerShape(6.dp)), Alignment.Center) {
                            Text(if (mm == 0) "–" else "${(mm / 10f).roundToInt()}", style = MaterialTheme.typography.labelSmall, maxLines = 1, color = if (near > 0.5f) c.onPrimary else c.onSurface)
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Live data

@Composable
fun LiveDataScreen(state: LiveDataState, onBack: () -> Unit, contentPadding: PaddingValues = PaddingValues()) {
    val s = state.status
    CardPage(
        contentPadding,
        top = { BackLine(stringResource(R.string.live_data), onBack) },
        main = {
            if (s?.sensorOk != true) Message(stringResource(whyNoImage(state.linked, state.problem)))
            else MainCard {
                // Two lines that must be told apart, neither of them in a color of danger.
                val left = MaterialTheme.colorScheme.primary
                val right = MaterialTheme.colorScheme.onSurfaceVariant
                TwoNumbers(top = 16.dp) {
                    val hot = stringResource(R.string.hot_pixels)
                    Number(stringResource(R.string.temp_1, s.peakLeftC), null, stringResource(R.string.word_and_why, stringResource(R.string.side_left), "$hot ${s.hotLeft}"), left)
                    Number(stringResource(R.string.temp_1, s.peakRightC), null, stringResource(R.string.word_and_why, stringResource(R.string.side_right), "$hot ${s.hotRight}"), right)
                }
                val ext = AppTheme.extended
                LiveLineChart(
                    title = stringResource(R.string.chart_peak),
                    series = listOf(
                        Series(stringResource(R.string.side_left), left, state.samples.map { it.atMs to it.peakLeftC }),
                        Series(stringResource(R.string.side_right), right, state.samples.map { it.atMs to it.peakRightC }),
                    ),
                    guides = listOf(s.triggerC to ext.caution.line, s.warningC to ext.warning.line, s.criticalC to ext.critical.line),
                    unit = "°", modifier = Modifier.padding(start = 22.dp, end = 22.dp, bottom = 18.dp),
                )
            }
        },
        more = {
            if (s != null) {
                val yes = stringResource(R.string.yes)
                val no = stringResource(R.string.no)
                Table(
                    stringResource(R.string.set_vibration),
                    stringResource(R.string.vib_now) to stringResource(patternName(s.pattern)),
                    stringResource(R.string.part_motors) to stringResource(R.string.motors_on, s.motorCount),
                    stringResource(R.string.strength) to stringResource(R.string.battery_percent, s.strengthPercent),
                )
                Table(
                    stringResource(R.string.flags),
                    stringResource(R.string.thermal_camera) to if (s.sensorOk) yes else no, stringResource(R.string.distance_sensor) to if (s.distanceOk) yes else no,
                    stringResource(R.string.part_camera) to if (s.cameraOk) yes else no, stringResource(R.string.fuel_gauge) to if (s.fuelGaugeOk) yes else no,
                    stringResource(R.string.part_display) to if (s.displayOk) yes else no,
                )
                Table(
                    stringResource(R.string.set_levels),
                    *listOf(Severity.CRITICAL to s.criticalC, Severity.WARNING to s.warningC, Severity.CAUTION to s.triggerC, Severity.COLD to s.coldC)
                        .map { (severity, limit) -> stringResource(severity.labelRes) to stringResource(R.string.temp_1, limit) }.toTypedArray(),
                )
                Table(stringResource(R.string.firmware), stringResource(R.string.sensor_board) to s.sensorFirmware, stringResource(R.string.camera_board) to (s.cameraFirmware ?: "—"))
            }
        },
    )
}

/** What the motors are playing (`pattern_id` in PROTOCOL.md 7.12). */
@StringRes
private fun patternName(pattern: Int) = when (pattern) {
    0x00 -> R.string.vib_none
    0x01, 0x12 -> R.string.function_grasp
    0x02 -> R.string.vib_temperature
    0x10 -> R.string.vib_switched
    0x11 -> R.string.vib_no_vision
    0x13, 0x14 -> R.string.vib_low_battery
    0x20 -> R.string.vib_danger
    0x21 -> R.string.vib_cleared
    0x30 -> R.string.vib_fault
    else -> R.string.vib_test
}

// ---------------------------------------------------------------- Hardware check

/** Runs the glove's own check of every part. The parts are drawn as the results come in. */
@Composable
fun HardwareCheckScreen(
    state: HardwareCheckState,
    connected: Boolean,
    onStart: () -> Unit,
    onTestMotor: (Motor) -> Unit,
    onBack: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var playing by remember { mutableStateOf(false) }
    CardPage(
        contentPadding,
        top = { BackLine(stringResource(R.string.hardware_check), onBack) },
        main = {
            MainCard {
                GloveCheck(
                    STEPS, { step -> look(state.results[CHECKS.first { it.step === step }.item]) }, state.run, state.running, state.healthy,
                    tried = state.motor.motor?.takeIf { state.motor.busy }, onPlaying = { playing = it },
                )
                Text(
                    when {
                        state.stopped -> stringResource(R.string.check_stopped)
                        !connected -> stringResource(R.string.connect_to_view)
                        // The picture says it when all is well.
                        state.message != null && !state.healthy -> state.message
                        else -> stringResource(R.string.hardware_check_desc)
                    },
                    Modifier.padding(horizontal = 22.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val busy = state.running || playing
                MainButton(stringResource(if (busy) R.string.checking else R.string.start_check), onStart, Modifier.fillMaxWidth().padding(22.dp), connected && !busy)
            }
        },
        more = {
            if (state.results.isNotEmpty() || state.running) InfoCard { for (check in CHECKS) CheckRow(check, state.results[check.item], state.running) }
            MotorTestCard(state.motor, connected && !state.running, onTestMotor)
        },
    )
}

private fun look(r: GloveProtocol.TestResult?) = when (r?.verdict) {
    GloveProtocol.VERDICT_PASS, GloveProtocol.VERDICT_LOOK -> PartLook.FINE
    GloveProtocol.VERDICT_FAIL -> PartLook.BROKEN
    else -> PartLook.UNKNOWN
}

@Composable
private fun CheckRow(check: Check, r: GloveProtocol.TestResult?, running: Boolean) = InfoRow(Modifier.semantics(mergeDescendants = true) {}) {
    val c = MaterialTheme.colorScheme
    val bad = r?.verdict == GloveProtocol.VERDICT_FAIL
    Box(Modifier.size(24.dp), Alignment.Center) {
        when (r?.verdict) {
            GloveProtocol.VERDICT_PASS -> Icon(Signs.check, null, tint = c.primary)
            GloveProtocol.VERDICT_FAIL -> Icon(Signs.close, null, tint = AppTheme.extended.critical.text)
            GloveProtocol.VERDICT_LOOK -> Icon(Signs.eyeOpen, null)
        }
    }
    TitleAndText(stringResource(check.name), r?.text?.ifEmpty { null })
    Text(
        stringResource(when (r?.verdict) {
            GloveProtocol.VERDICT_PASS -> R.string.check_pass
            GloveProtocol.VERDICT_FAIL -> R.string.check_fail
            GloveProtocol.VERDICT_LOOK -> R.string.check_look
            else -> if (running && (r == null || r.verdict == GloveProtocol.VERDICT_RUNNING)) R.string.check_waiting else R.string.check_not_done
        }),
        style = MaterialTheme.typography.bodySmall, color = if (bad) AppTheme.extended.critical.text else c.onSurfaceVariant,
    )
}

/** One button per motor, laid out like the hand. The numbers are the ones on the wiring. */
@Composable
private fun MotorTestCard(test: MotorTest, enabled: Boolean, onTest: (Motor) -> Unit) = InfoCard {
    InfoRow {
        Column(Modifier.weight(1f).padding(vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.motor_test), style = MaterialTheme.typography.titleSmall)
            for (row in MOTOR_ROWS) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (m in row) if (m == null) Spacer(Modifier.weight(1f)) else MotorButton(m, test.busy && test.motor == m, enabled, Modifier.weight(1f)) { onTest(m) }
            }
            val name = test.motor?.let { stringResource(R.string.motor_number, it.bit + 1) }.orEmpty()
            Text(
                when (test.phase) {
                    MotorTest.Phase.IDLE -> stringResource(R.string.motor_test_hint)
                    MotorTest.Phase.WAITING, MotorTest.Phase.BUZZING -> stringResource(R.string.motor_test_buzzing, name)
                    MotorTest.Phase.DONE -> stringResource(R.string.motor_test_done, name)
                    MotorTest.Phase.STOPPED -> stringResource(R.string.motor_test_stopped, name, test.reason)
                    MotorTest.Phase.NO_ANSWER -> stringResource(R.string.motor_test_no_answer)
                },
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Null: no motor there. */
private val MOTOR_ROWS = listOf(listOf(null, Motor.FRONT, null), listOf(Motor.LEFT, null, Motor.RIGHT), listOf(null, Motor.BACK, null))

@Composable
private fun MotorButton(motor: Motor, on: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier.graphicsLayer { alpha = if (enabled) 1f else 0.6f }.clip(Round.press).background(if (on) c.primary else c.surfaceContainer)
            .clickable(enabled, role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(vertical = 6.dp),
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        val ink = if (on) c.onPrimary else c.onSurface
        Text(stringResource(motor.labelRes), style = MaterialTheme.typography.labelLarge, color = ink)
        Text(stringResource(R.string.motor_number, motor.bit + 1), style = MaterialTheme.typography.labelSmall, color = ink)
    }
}

/** [step]: what of it shows on the model. */
private class Check(val item: Int, @param:StringRes val name: Int, val step: CheckStep? = null)

private fun stepOf(part: Part, vararg around: String) = CheckStep(part, part.pieces + around)

/** The parts in the order the glove checks them (PROTOCOL.md 7.16). */
private val CHECKS = listOf(
    Check(0x02, R.string.check_front_wires, CheckStep(null, listOf("head", "socket"))), Check(0x03, R.string.check_back_wires),
    Check(0x04, R.string.thermal_camera, stepOf(Part.THERMAL)), Check(0x05, R.string.distance_sensor, stepOf(Part.DISTANCE)),
    Check(0x06, R.string.part_battery, stepOf(Part.BATTERY, "lid", "box_pad")), Check(0x07, R.string.part_display),
    Check(0x08, R.string.check_boards, stepOf(Part.BOARD)), Check(0x09, R.string.part_camera, stepOf(Part.CAMERA)),
)
private val STEPS = CHECKS.mapNotNull { it.step }

// ---------------------------------------------------------------- Chart

private data class Series(val label: String, val color: Color, val points: List<Pair<Long, Float>>)

/** Goes on between two readings, so that the chart scrolls evenly. */
private val CLOCK = flow { while (true) { emit(SystemClock.elapsedRealtime()); delay(100) } }

/**
 * Scrolling line chart of the last [LiveDataViewModel.WINDOW_MS]: newest on the right.
 * [guides] are dashed horizontal lines (alert levels); they widen the range only when close to the data.
 */
@Composable
private fun LiveLineChart(
    title: String,
    series: List<Series>,
    unit: String,
    guides: List<Pair<Float, Color>>,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val grid = MaterialTheme.colorScheme.outlineVariant
    val values = series.flatMap { s -> s.points.map { it.second } }
    val (lo, hi) = run {
        val dataLo = values.minOrNull() ?: 20f
        val dataHi = values.maxOrNull() ?: 40f
        // Show the caution line, and the others once the data gets within 10 °C of them.
        val shown = guides.mapIndexedNotNull { i, (v, _) -> v.takeIf { i == 0 || v - dataHi < 10f } }
        val top = maxOf(dataHi, shown.maxOrNull() ?: dataHi) + 5f
        val bottom = minOf(dataLo, 20f) - 5f
        floor(bottom / 10f) * 10f to ceil(top / 10f) * 10f
    }
    val span = (hi - lo).coerceAtLeast(1f)
    // Read only while drawing: a tick draws the chart again, and nothing else.
    val nowMs by CLOCK.collectAsStateWithLifecycle(SystemClock.elapsedRealtime())

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            series.forEach { s ->
                Box(Modifier.padding(start = 10.dp).size(8.dp).clip(CircleShape).background(s.color))
                Text(" " + s.label, style = MaterialTheme.typography.labelSmall)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(140.dp)) {
            val axisW = 32.dp.toPx()
            val plotW = size.width - axisW
            fun y(v: Float) = size.height - (v - lo) / span * size.height
            fun x(t: Long) = axisW + (1f - (nowMs - t).toFloat() / LiveDataViewModel.WINDOW_MS) * plotW

            // Horizontal grid with labels
            val steps = 4
            for (i in 0..steps) {
                val v = lo + span * i / steps
                val yy = y(v).coerceIn(0.5f, size.height - 0.5f)
                drawLine(grid, Offset(axisW, yy), Offset(size.width, yy), 1.dp.toPx())
                val text = measurer.measure("${v.roundToInt()}$unit", labelStyle)
                drawText(text, topLeft = Offset(0f, (yy - text.size.height / 2f).coerceIn(0f, size.height - text.size.height)))
            }
            // Alert levels
            val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
            guides.forEach { (v, c) ->
                if (v in lo..hi) drawLine(c, Offset(axisW, y(v)), Offset(size.width, y(v)), 1.5.dp.toPx(), pathEffect = dash)
            }
            // Data
            series.forEach { s ->
                if (s.points.size < 2) return@forEach
                val path = Path()
                s.points.forEachIndexed { i, (t, v) ->
                    val p = Offset(x(t).coerceIn(axisW, size.width), y(v.coerceIn(lo, hi)))
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                drawPath(path, s.color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}
