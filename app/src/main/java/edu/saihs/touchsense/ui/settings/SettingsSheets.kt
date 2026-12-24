package edu.saihs.touchsense.ui.settings

import android.app.LocaleManager
import android.os.LocaleList as AndroidLocaleList
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.SavedDevice
import edu.saihs.touchsense.link.Signal
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.buzzOf
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.InfoRow
import edu.saihs.touchsense.ui.components.MARGIN
import edu.saihs.touchsense.ui.components.MainButton
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.MotorSwitches
import edu.saihs.touchsense.ui.components.NoteRow
import edu.saihs.touchsense.ui.components.PlainIconButton
import edu.saihs.touchsense.ui.components.QuietButton
import edu.saihs.touchsense.ui.components.Rhythm
import edu.saihs.touchsense.ui.components.SPACE
import edu.saihs.touchsense.ui.components.SectionHead
import edu.saihs.touchsense.ui.components.SignalSign
import edu.saihs.touchsense.ui.components.SignalTrace
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.severityIcon
import edu.saihs.touchsense.ui.components.signalName
import edu.saihs.touchsense.ui.components.stateName
import edu.saihs.touchsense.ui.glove.codeOf
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.Round
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Which settings sheet is open. Each one holds a single topic. */
enum class SettingsSheet { VIBRATION, GRASP, WIFI, LANGUAGE, DEVELOPER }

/** The frame of every settings sheet: fully open, with its name and one sentence. Cards look on it as they do on a page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SheetFrame(title: String, text: String?, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(
    onDismissRequest = onDismiss,
    // Fully expanded only: these sheets are short. (rememberBottomSheetState replaces this in M3 1.5.)
    sheetState = @Suppress("DEPRECATION") rememberModalBottomSheetState(skipPartiallyExpanded = true),
    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface,
    // A long sheet scrolls on behind the gesture bar.
    contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top) },
) {
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 20.dp), Arrangement.spacedBy(SPACE)) {
        Column(Modifier.padding(horizontal = 22.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            if (text != null) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        content()
    }
}

// ---------------------------------------------------------------- Developer

/** Settings > Developer: opens the live pages. */
@Composable
fun DeveloperSheet(onSensorView: () -> Unit, onGloveView: () -> Unit, onLiveData: () -> Unit, onHardwareCheck: () -> Unit, onDismiss: () -> Unit) =
    SheetFrame(stringResource(R.string.developer), null, onDismiss) {
        InfoCard {
            Way(Signs.temperature, R.string.sensor_view, R.string.sensor_view_summary, onSensorView)
            Way(Signs.eyeOpen, R.string.glove_view, R.string.glove_view_summary, onGloveView)
            Way(Signs.chart, R.string.live_data, R.string.live_data_summary, onLiveData)
            Way(Signs.check, R.string.hardware_check, R.string.hardware_check_summary, onHardwareCheck)
        }
    }

@Composable
private fun Way(icon: ImageVector, title: Int, text: Int, onClick: () -> Unit) = NoteRow(stringResource(title), stringResource(text), onClick) { Icon(icon, null, Modifier.size(24.dp)) }

// ---------------------------------------------------------------- Vibration

/**
 * The motors as they sit on the hand, how strong they may get, and what every rhythm means. [motors]: the ones switched
 * on (Motor masks), also without a link.
 */
@Composable
fun VibrationSheet(
    connection: ConnectionState,
    status: DeviceStatus?,
    motors: Int,
    onSetMotor: (Motor, Boolean) -> Unit,
    onWristSides: () -> Unit,
    onSetStrength: (Int) -> Unit,
    onSetBuzzer: (Boolean) -> Unit,
    onSelfTest: () -> Unit,
    onTestOne: () -> Unit,
    onDismiss: () -> Unit,
) {
    val connected = connection == ConnectionState.Connected && status != null
    // A glove with six motors whose left and right one at the wrist are off looks like one with four. Whoever switches them
    // off here still sees six until the sheet is closed: the switches must not move under the finger.
    var seenSix by rememberSaveable { mutableStateOf(false) }
    val looksFour = Motor.isFour(motors)
    LaunchedEffect(connected, looksFour) { if (connected && !looksFour) seenSix = true }
    val four = looksFour && !seenSix
    SheetFrame(stringResource(R.string.set_vibration), stringResource(if (connected) R.string.vibration_desc else R.string.connect_to_change), onDismiss) {
        MainCard {
            MotorSwitches(status?.motors ?: 0, four, connected, onSetMotor, Modifier.align(Alignment.CenterHorizontally).padding(top = 14.dp))
            SettingSlider(
                stringResource(R.string.strength), status?.motorStrength ?: GloveProtocol.STRENGTH_MAX,
                GloveProtocol.STRENGTH_MIN..GloveProtocol.STRENGTH_MAX, connected,
                text = { stringResource(R.string.battery_percent, (it * 100f / 255).roundToInt()) }, onSetStrength,
                Modifier.padding(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 12.dp),
            )
        }
        InfoCard {
            InfoRow(Modifier.toggleable(status?.buzzer ?: true, enabled = connected, role = Role.Switch, onValueChange = onSetBuzzer)) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.buzzer), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.buzzer_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = status?.buzzer ?: true, onCheckedChange = null, enabled = connected)
            }
            // The way back for a glove with six.
            if (four && connected) InfoRow(onClick = onWristSides) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.six_motors), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.six_motors_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(stringResource(R.string.six_motors_on), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = MARGIN), Arrangement.spacedBy(8.dp)) {
            QuietButton(stringResource(R.string.test_motors), onSelfTest, Modifier.weight(1f), connected)
            QuietButton(stringResource(R.string.motor_test), onTestOne, Modifier.weight(1f), connected)
        }
        SectionHead(stringResource(R.string.rhythms))
        InfoCard { for (s in RHYTHMS) RhythmRow(s) }
    }
}

/** The warnings, the worst first. */
private val RHYTHMS = listOf(Severity.SHARP, Severity.WARNING, Severity.CAUTION, Severity.COLD)

/** One warning as a hand feels it: a dark piece for as long as the motors run. */
@Composable
private fun RhythmRow(s: Severity) = InfoRow(Modifier.semantics(mergeDescendants = true) {}) {
    Icon(severityIcon(s), null, Modifier.size(24.dp), tint = AppTheme.extended.severity(s).text)
    Column(Modifier.weight(1f)) {
        Text(if (s == Severity.WARNING) stringResource(R.string.hot_and_worse) else stringResource(s.labelRes), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(codeOf(s)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Rhythm(remember(s) { buzzOf(s) }, height = 12.dp, perSecond = 44.dp)
}

/** Label and value above a slider; [onChange] is called once, when the finger lets go. */
@Composable
private fun SettingSlider(label: String, value: Int, range: IntRange, enabled: Boolean, text: @Composable (Int) -> String, onChange: (Int) -> Unit, modifier: Modifier = Modifier, above: @Composable (Int) -> Unit = {}) {
    // Follows the glove, except while the slider is being moved.
    var position by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(modifier) {
        above(position.roundToInt())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(text(position.roundToInt()), style = MaterialTheme.typography.titleLarge)
        }
        @Suppress("DEPRECATION") // simple value/onValueChange form is all this needs
        Slider(
            value = position.coerceIn(range.first.toFloat(), range.last.toFloat()),
            onValueChange = { position = it },
            onValueChangeFinished = { onChange(position.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            enabled = enabled,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

// ---------------------------------------------------------------- Grasp assistance

@Composable
fun GraspSheet(connection: ConnectionState, status: DeviceStatus?, onSetNear: (Int) -> Unit, onDismiss: () -> Unit) {
    val connected = connection == ConnectionState.Connected && status != null
    SheetFrame(stringResource(R.string.set_grasp), stringResource(if (!connected) R.string.connect_to_change else if (Motor.isFour(status.motors)) R.string.grasp_desc_four else R.string.grasp_desc), onDismiss) {
        MainCard {
            SettingSlider(
                stringResource(R.string.near_distance), status?.nearCm ?: 15,
                GloveProtocol.NEAR_MIN_CM..GloveProtocol.NEAR_MAX_CM, connected,
                text = { stringResource(R.string.value_cm, it) }, onSetNear,
                Modifier.padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 12.dp),
            ) { Reach(it, Modifier.padding(bottom = 14.dp)) }
        }
    }
}

/** How far the glove feels, and how the pulses get closer together until [near] cm, where they are fastest. */
@Composable
private fun Reach(near: Int, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Canvas(modifier.fillMaxWidth().height(46.dp)) {
        val far = GloveProtocol.NEAR_MAX_CM.toFloat()
        val pen = 2.dp.toPx()
        fun x(cm: Float) = cm / far * (size.width - 2 * pen) + pen
        val base = size.height - pen
        // As the hand feels it from far to near: one stroke for each pulse.
        drawRoundRect(c.primaryContainer, Offset.Zero, Size(x(near.toFloat()), base), CornerRadius(8.dp.toPx()))
        var cm = 0f
        while (cm <= far) {
            val fast = cm <= near
            drawLine(if (fast) c.primary else c.onSurfaceVariant, Offset(x(cm), base * 0.28f), Offset(x(cm), base * 0.72f), pen, StrokeCap.Round)
            cm += if (fast) 2.5f else 2.5f + (cm - near) / (far - near + 1) * 9f
        }
    }
}

// ---------------------------------------------------------------- Connection

@Composable
internal fun connectedThrough(device: SavedDevice?): String = when (device) {
    is SavedDevice.Hotspot -> stringResource(R.string.via_glove_hotspot)
    is SavedDevice.Address -> device.host
    null -> stringResource(R.string.not_set_up)
}

/** The firmware's defaults (firmware/vision). Every glove adds 4 characters of its own after the "-". */
internal val DEFAULT_GLOVE = SavedDevice.Hotspot("TouchSense-", "touchsense")
private const val DEFAULT_HOST = "touchsense.local"

/** Names and addresses need the Latin keyboard, also when the phone is set to Chinese. */
private val LATIN = LocaleList("en")

/** A plain name or IPv4 address; anything else would not make a valid URL. */
private val HOST = Regex("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?")

/** How well the glove is heard, and how it is reached: through its own hotspot, or at an address on the phone's hotspot. */
@Composable
fun WifiSheet(
    device: SavedDevice?, connection: ConnectionState, signal: Signal?, trace: (seconds: Int) -> List<Int?>, drops: () -> Int, onSelect: (SavedDevice) -> Unit, onDismiss: () -> Unit,
) {
    val hotspot = device as? SavedDevice.Hotspot ?: DEFAULT_GLOVE
    SheetFrame(stringResource(R.string.set_link), stringResource(R.string.wifi_sheet_desc), onDismiss) {
        if (device != null) SignalCard(connection, signal, trace, drops)
        var ssid by rememberSaveable { mutableStateOf(hotspot.ssid) }
        var pass by rememberSaveable { mutableStateOf(hotspot.password) }
        var host by rememberSaveable { mutableStateOf((device as? SavedDevice.Address)?.host ?: DEFAULT_HOST) }
        var showPass by rememberSaveable { mutableStateOf(false) }
        FieldsAndButton {
            val valid = ssid.isNotEmpty() && (pass.isEmpty() || pass.length >= 8)
            fun connect() { onSelect(SavedDevice.Hotspot(ssid, pass)); onDismiss() }
            Text(stringResource(R.string.via_glove_hotspot), Modifier.padding(top = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                ssid, { ssid = it.trim().take(32) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.hotspot_name)) }, singleLine = true, shape = Round.info,
                supportingText = { Text(stringResource(R.string.hotspot_name_hint)) },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, hintLocales = LATIN, imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                pass, { pass = it.take(63) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.password)) }, singleLine = true, shape = Round.info,
                supportingText = { Text(stringResource(R.string.password_hint)) },
                visualTransformation = if (showPass) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) connect() }),
                trailingIcon = {
                    PlainIconButton(if (showPass) Signs.eyeClosed else Signs.eyeOpen, stringResource(if (showPass) R.string.hide_password else R.string.show_password), { showPass = !showPass })
                },
            )
            MainButton(stringResource(R.string.connect_to_hotspot), ::connect, Modifier.fillMaxWidth(), enabled = valid)
        }
        FieldsAndButton {
            val valid = HOST.matches(host)
            fun connect() { onSelect(SavedDevice.Address(host)); onDismiss() }
            Text(stringResource(R.string.via_phone_hotspot), Modifier.padding(top = 6.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                host, { host = it.trim() }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.glove_address)) }, singleLine = true, shape = Round.info,
                supportingText = { Text(stringResource(R.string.glove_address_hint)) },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, hintLocales = LATIN, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (valid) connect() }),
            )
            QuietButton(stringResource(R.string.connect_to_address), ::connect, Modifier.fillMaxWidth(), enabled = valid)
        }
    }
}

/** What is typed and the button that uses it: while the keyboard is open, both are above it. */
@Composable
private fun FieldsAndButton(content: @Composable ColumnScope.() -> Unit) {
    val place = remember { BringIntoViewRequester() }
    var typing by remember { mutableStateOf(false) }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(typing, keyboard) { if (typing && keyboard > 0) place.bringIntoView() }
    Column(Modifier.bringIntoViewRequester(place).onFocusChanged { typing = it.hasFocus }.padding(horizontal = 22.dp), Arrangement.spacedBy(8.dp), content = content)
}

/** The last two minutes of the link: the place to look when it breaks again and again. */
@Composable
private fun SignalCard(connection: ConnectionState, signal: Signal?, trace: (seconds: Int) -> List<Int?>, drops: () -> Int) {
    val now by produceState(trace(TRACE_S) to drops()) { while (true) { delay(1_000); value = trace(TRACE_S) to drops() } }
    val linked = connection == ConnectionState.Connected
    MainCard {
        Row(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            SignalSign(if (linked) signal?.bars ?: 0 else 0, Modifier.size(27.dp, 20.dp))
            Text(
                stringResource(if (!linked) stateName(connection) else signal?.let { signalName(it.bars) } ?: R.string.signal_unknown), Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
            )
            if (linked && signal != null) Text(stringResource(R.string.value_dbm, signal.dbm), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SignalTrace(now.first, Modifier.padding(horizontal = 22.dp, vertical = 10.dp))
        Text(
            (if (now.second == 0) stringResource(R.string.drops_none) else pluralStringResource(R.plurals.drops, now.second, now.second)) + "\n" + stringResource(R.string.signal_limit),
            Modifier.padding(start = 22.dp, end = 22.dp, bottom = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val TRACE_S = 120

// ---------------------------------------------------------------- Language

/** App languages: null tag = follow the system. */
private val LANGUAGES = listOf(null to R.string.language_system, "en" to R.string.language_en, "zh-TW" to R.string.language_zh_tw)

private fun appLocaleTag(context: android.content.Context): String? =
    context.getSystemService(LocaleManager::class.java).applicationLocales.takeIf { !it.isEmpty }?.get(0)?.toLanguageTag()

@Composable
internal fun currentLanguageLabel(): String {
    val tag = appLocaleTag(LocalContext.current)
    return stringResource(LANGUAGES.firstOrNull { it.first == tag }?.second ?: R.string.language_system)
}

@Composable
fun LanguageSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val current = appLocaleTag(context)
    SheetFrame(stringResource(R.string.language), null, onDismiss) {
        InfoCard {
            LANGUAGES.forEach { (tag, label) ->
                InfoRow(
                    Modifier.selectable(selected = tag == current, role = Role.RadioButton) {
                        // Android saves the choice and recreates the activity in the new language.
                        context.getSystemService(LocaleManager::class.java).applicationLocales =
                            if (tag == null) AndroidLocaleList.getEmptyLocaleList() else AndroidLocaleList.forLanguageTags(tag)
                        onDismiss()
                    },
                ) {
                    Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (tag == current) Icon(Signs.check, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}
