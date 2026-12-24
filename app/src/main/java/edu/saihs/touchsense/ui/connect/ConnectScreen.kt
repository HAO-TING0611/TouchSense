package edu.saihs.touchsense.ui.connect

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.activity.compose.LocalActivity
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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
import kotlinx.coroutines.delay

/** Notifications are optional; Android 17 also asks before an app may use the local network. */
private val PERMISSIONS = listOfNotNull(
    Manifest.permission.POST_NOTIFICATIONS,
    Manifest.permission.ACCESS_LOCAL_NETWORK.takeIf { Build.VERSION.SDK_INT >= 37 },
).toTypedArray()

/** What has to be done next, and the button for it. */
private class Step(@param:StringRes val title: Int, @param:StringRes val text: Int, @param:StringRes val button: Int, val onClick: () -> Unit)

@Composable
fun ConnectScreen(
    onSelect: (SavedDevice) -> Unit,
    onOtherWay: () -> Unit,
    onOpenLanguage: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(),
) {
    val context = LocalContext.current
    fun isWifiOn() = context.getSystemService(WifiManager::class.java).isWifiEnabled
    var wifiOn by remember { mutableStateOf(isWifiOn()) }
    var networkAllowed by remember { mutableStateOf(DeviceRepository.hasLocalNetworkPermission(context)) }
    // Notifications are asked for once; the app also works without them.
    var asked by rememberSaveable { mutableStateOf(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) }
    val activity = LocalActivity.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        asked = true
        networkAllowed = DeviceRepository.hasLocalNetworkPermission(context)
        // Android asks no more than twice and then refuses at once: from there on only its settings help.
        val network = Manifest.permission.ACCESS_LOCAL_NETWORK
        if (answers[network] == false && activity?.shouldShowRequestPermissionRationale(network) == false) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        // The quick settings switch Wi-Fi without pausing the app, and Wi-Fi takes a moment to come up: so look again and again.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                wifiOn = isWifiOn()
                networkAllowed = DeviceRepository.hasLocalNetworkPermission(context)
                delay(1_000)
            }
        }
    }

    val allowed = networkAllowed && asked
    val step = when {
        !allowed -> Step(R.string.allow_nearby, R.string.permission_body, R.string.continue_) { launcher.launch(PERMISSIONS) }
        !wifiOn -> Step(R.string.wifi_off, R.string.wifi_off_text, R.string.open_wifi_settings) { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
        else -> Step(R.string.setup_title, R.string.setup_body, R.string.connect_to_glove) { onSelect(DEFAULT_GLOVE) }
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
                    Text(stringResource(step.title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(step.text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Gap(12.dp)
                    MainButton(stringResource(step.button), step.onClick, Modifier.fillMaxWidth())
                }
            }
        },
        more = {
            if (allowed) InfoCard {
                NoteRow(stringResource(R.string.via_phone_hotspot), stringResource(R.string.via_phone_hotspot_desc), onOtherWay) { Icon(Signs.wifi, null, Modifier.size(24.dp)) }
            }
        },
    )
}
