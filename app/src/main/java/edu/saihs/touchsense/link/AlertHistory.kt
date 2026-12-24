package edu.saihs.touchsense.link

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.core.content.edit
import edu.saihs.touchsense.data.AlertDao
import edu.saihs.touchsense.data.AlertEntity
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The alert history on this phone: writes down what the glove warns about, and knows what the user has seen of it. */
class AlertHistory(
    private val dao: AlertDao, private val prefs: SharedPreferences, scope: CoroutineScope, glove: GloveLink,
    /** The user's own critical level in °C. */
    criticalC: StateFlow<Float>,
) {
    private val _newAlerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)
    /** Alerts as they happen (for notifications). */
    val newAlerts: SharedFlow<Alert> = _newAlerts

    /** All alerts, the newest first, without their thermal images. */
    val alerts: Flow<List<Alert>> = dao.observeAll().map { list -> list.map { it.toAlert() } }.flowOn(Dispatchers.Default)

    /** One alert with its thermal image; null once it is deleted. */
    fun alert(id: Long): Flow<Alert?> = dao.observe(id).map { it?.toAlert() }

    private val _seen = MutableStateFlow(prefs.getLong(KEY_SEEN, 0))
    /** The newest alert that the user has looked at. Those with a higher id are new; ids are never used twice. */
    val seen: StateFlow<Long> = _seen.asStateFlow()

    fun setSeen(id: Long) {
        if (id <= _seen.value) return
        prefs.edit { putLong(KEY_SEEN, id) }
        _seen.value = id
    }

    suspend fun clear() = dao.clear()

    /** Deletes one alert; returns it so the UI can offer Undo. */
    suspend fun delete(id: Long): AlertEntity? = dao.get(id)?.also { dao.delete(id) }

    suspend fun restore(alert: AlertEntity) {
        dao.insert(alert)   // keeps its id, so it lands back in place
    }

    init {
        scope.launch {
            val tracker = AlertTracker()
            glove.reports.collect { report ->
                when (report) {
                    is GloveLink.Report.Sharp -> if (tracker.onSharp(report.alert, SystemClock.elapsedRealtime())) save(report.alert)
                    is GloveLink.Report.Alert -> tracker.onAlert(report.alert)
                    is GloveLink.Report.Frame -> {
                        val warning = glove.state.value.params[GloveProtocol.P_HOT_STRONG] ?: return@collect
                        tracker.onFrame(report.heat, criticalLevel(criticalC.value, warning)).forEach { save(it) }
                    }
                    GloveLink.Report.Closed -> tracker.clear()
                }
            }
        }
    }

    private suspend fun save(alert: GloveProtocol.SharpAlert) = save(
        AlertEntity(
            severity = Severity.SHARP.code,
            side = Side.BOTH.bits,
            maxTempCenti = 0,
            timestampMillis = System.currentTimeMillis(),
            hazard = alert.hazard?.code,
            distanceMm = alert.distanceMm,
        ),
    )

    private suspend fun save(found: AlertTracker.Found) {
        val bytes = ByteBuffer.allocate(Heat.PIXELS * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(found.heat.frame)
        save(
            AlertEntity(
                severity = found.severity.code,
                side = found.side.bits,
                maxTempCenti = found.temp,
                timestampMillis = System.currentTimeMillis(),
                snapshot = bytes.array(),
            ),
        )
    }

    private suspend fun save(entity: AlertEntity) {
        _newAlerts.tryEmit(entity.copy(id = dao.insert(entity)).toAlert())
    }

    private companion object {
        const val KEY_SEEN = "seen_alert"
    }
}
