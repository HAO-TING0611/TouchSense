package edu.saihs.touchsense.ui.connect

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.SavedDevice
import edu.saihs.touchsense.ui.components.AppName
import edu.saihs.touchsense.ui.components.CardPage
import edu.saihs.touchsense.ui.components.Gap
import edu.saihs.touchsense.ui.components.InfoCard
import edu.saihs.touchsense.ui.components.MainButton
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.NoteRow
import edu.saihs.touchsense.ui.components.PlainIconButton
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.TopLine
import edu.saihs.touchsense.ui.components.isWide
import edu.saihs.touchsense.ui.glove.QuietGlove
import edu.saihs.touchsense.ui.settings.DEFAULT_GLOVE
import kotlinx.coroutines.launch

/** Notifications are optional; Android 17 also asks before an app may use the local network. */
private val PERMISSIONS = listOfNotNull(
    Manifest.permission.POST_NOTIFICATIONS,
    Manifest.permission.ACCESS_LOCAL_NETWORK.takeIf { Build.VERSION.SDK_INT >= 37 },
).toTypedArray()

@Composable
fun ConnectScreen(
    onSelect: (SavedDevice) -> Unit,
    onOtherWay: () -> Unit,
    onOpenLanguage: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
) {
    val context = LocalContext.current
    fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    fun isWifiOn() = context.getSystemService(WifiManager::class.java).isWifiEnabled
    var wifiOn by remember { mutableStateOf(isWifiOn()) }
    var networkAllowed by remember { mutableStateOf(DeviceRepository.hasLocalNetworkPermission(context)) }
    // Notifications are asked for once; the app also works without them.
    var asked by rememberSaveable { mutableStateOf(granted(Manifest.permission.POST_NOTIFICATIONS)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        networkAllowed = DeviceRepository.hasLocalNetworkPermission(context)
    }
    LifecycleResumeEffect(Unit) {
        wifiOn = isWifiOn()
        networkAllowed = DeviceRepository.hasLocalNetworkPermission(context)
        onPauseOrDispose { }
    }

    CardPage(
        contentPadding,
        top = {
            TopLine(start = 16.dp) {
                AppName(Modifier.weight(1f))
                PlainIconButton(Signs.globe, stringResource(R.string.language), onOpenLanguage)
            }
        },
        main = {
            MainCard {
                Box {
                    QuietGlove(Modifier.fillMaxWidth().height(if (isWide()) 150.dp else 290.dp), alive = true)
                    Text(stringResource(R.string.tagline), Modifier.padding(start = 22.dp, top = 16.dp, end = 22.dp), style = MaterialTheme.typography.titleLarge)
                }
                Column(Modifier.fillMaxWidth().padding(start = 22.dp, top = 8.dp, end = 22.dp, bottom = 22.dp), Arrangement.spacedBy(4.dp)) {
                    val (title, text) = when {
                        !networkAllowed || !asked -> R.string.allow_nearby to R.string.permission_body
                        !wifiOn -> R.string.wifi_off to R.string.wifi_off_text
                        else -> R.string.setup_title to R.string.setup_body
                    }
                    Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Gap(12.dp)
                    when {
                        !networkAllowed || !asked -> MainButton(stringResource(R.string.continue_), { launcher.launch(PERMISSIONS) }, Modifier.fillMaxWidth())
                        !wifiOn -> MainButton(stringResource(R.string.open_wifi_settings), { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }, Modifier.fillMaxWidth())
                        else -> MainButton(stringResource(R.string.connect_to_glove), { onSelect(DEFAULT_GLOVE) }, Modifier.fillMaxWidth())
                    }
                }
            }
        },
        more = {
            if (networkAllowed && asked) InfoCard {
                NoteRow(stringResource(R.string.via_phone_hotspot), stringResource(R.string.via_phone_hotspot_desc), onOtherWay) { Icon(Signs.wifi, null, Modifier.size(24.dp)) }
            }
        },
    )
}
