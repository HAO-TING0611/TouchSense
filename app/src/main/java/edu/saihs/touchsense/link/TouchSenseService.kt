package edu.saihs.touchsense.link

import android.Manifest
import android.app.LocaleManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import edu.saihs.touchsense.MainActivity
import edu.saihs.touchsense.R
import edu.saihs.touchsense.TouchSenseApp
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Severity
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the link to the glove alive while the app is in the background and turns
 * sharp objects and WARNING / CRITICAL heat into notifications.
 */
class TouchSenseService : LifecycleService() {

    private val repo by lazy { (application as TouchSenseApp).container.repository }
    private val nm by lazy { getSystemService(NotificationManager::class.java) }

    /** A text in the language chosen for this app. While none of its screens is open, a service gets the phone's language. */
    private fun translated(id: Int, vararg args: Any): String {
        val chosen = getSystemService(LocaleManager::class.java).applicationLocales
        val context = if (chosen.isEmpty) this else createConfigurationContext(Configuration(resources.configuration).apply { setLocales(chosen) })
        return context.getString(id, *args)
    }

    override fun onCreate() {
        super.onCreate()
        createChannels()
        ServiceCompat.startForeground(
            this, ONGOING_ID, ongoing(translated(R.string.notif_connecting)),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        repo.start()
        lifecycleScope.launch {
            combine(repo.connection, repo.device, ::Pair).collect { (c, d) ->
                if (d == null) {   // forgotten by the user: nothing to keep alive
                    stopSelf()
                    return@collect
                }
                val text = when (c) {
                    ConnectionState.Connected -> translated(R.string.notif_connected_to, d.name)
                    ConnectionState.Connecting -> translated(R.string.notif_connecting_to, d.name)
                    else -> translated(R.string.notif_waiting_for, d.name)
                }
                nm.notify(ONGOING_ID, ongoing(text))
            }
        }
        lifecycleScope.launch { repo.history.newAlerts.collect(::notifyAlert) }
    }

    private fun notifyAlert(alert: Alert) {
        // Caution and cold are only felt on the glove and listed in the history.
        if (alert.severity == Severity.CAUTION || alert.severity == Severity.COLD) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val sharp = alert.severity == Severity.SHARP
        val word = translated(alert.severity.labelRes)
        val title = when {
            !sharp -> translated(R.string.level_and_temp, word, alert.maxTempC.roundToInt())
            alert.hazard != null -> translated(R.string.notif_sharp_title, translated(alert.hazard.labelRes))
            else -> word
        }
        val text = if (sharp) alert.distanceMm?.let { translated(R.string.notif_sharp_text, (it / 10f).roundToInt()) } else translated(alert.side.labelRes)
        val n = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_touchsense)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        nm.notify(ALERT_ID_BASE + (alert.id % MAX_SHOWN).toInt(), n)
    }

    private fun ongoing(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_LINK)
            .setSmallIcon(R.drawable.ic_stat_touchsense)
            .setContentTitle(translated(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp())
            .build()

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun createChannels() {
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_LINK, translated(R.string.channel_link), NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, translated(R.string.channel_alerts), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    companion object {
        private const val CHANNEL_LINK = "link"
        private const val CHANNEL_ALERTS = "alerts"
        private const val ONGOING_ID = 1
        private const val ALERT_ID_BASE = 1000
        /** A new alert takes the place of an old one: Android drops the notifications of an app that has too many, without a word. */
        private const val MAX_SHOWN = 20

        /** If a glove is chosen, connects to it and starts the service that keeps the link alive. */
        fun startIfReady(context: Context) {
            val app = context.applicationContext as TouchSenseApp
            val repo = app.container.repository
            if (repo.device.value == null) return
            // Not left to the service: it may run already, without the permission that the user has given just now. After a
            // hotspot that could not be joined the app waits for the user, or Android's dialog would open again and again.
            if (repo.problem.value != LinkProblem.HOTSPOT_NOT_JOINED) repo.start()
            ContextCompat.startForegroundService(context, Intent(context, TouchSenseService::class.java))
        }
    }
}
