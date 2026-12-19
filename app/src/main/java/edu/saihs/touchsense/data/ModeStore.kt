package edu.saihs.touchsense.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the Touch Sensor is asked to watch for. Only [TEMPERATURE] is supported by the firmware today. */
enum class SensingMode { TEMPERATURE, SHARP }

/** Remembers the mode picked on Home (kept on the phone; the device has no mode setting yet). */
class ModeStore(context: Context) {
    private val prefs = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
    private val _mode = MutableStateFlow(
        runCatching { SensingMode.valueOf(prefs.getString(KEY, null) ?: "") }.getOrDefault(SensingMode.TEMPERATURE),
    )
    val mode: StateFlow<SensingMode> = _mode

    fun set(mode: SensingMode) {
        _mode.value = mode
        prefs.edit().putString(KEY, mode.name).apply()
    }

    private companion object { const val KEY = "sensing_mode" }
}
