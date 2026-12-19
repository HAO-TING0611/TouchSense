package edu.saihs.touchsense.ui.nav

import edu.saihs.touchsense.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.ui.components.CircleIconButton
import edu.saihs.touchsense.ui.components.FloatingNavToolbar
import edu.saihs.touchsense.ui.components.MainTab
import edu.saihs.touchsense.ui.device.AlertLevelsScreen
import edu.saihs.touchsense.ui.device.DeviceScreen
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.Modifier
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import edu.saihs.touchsense.TouchSenseApp
import edu.saihs.touchsense.ble.ConnectionState
import edu.saihs.touchsense.ble.DeviceRepository
import edu.saihs.touchsense.ble.TouchSenseService
import edu.saihs.touchsense.model.WifiState
import edu.saihs.touchsense.ui.connect.ConnectScreen
import edu.saihs.touchsense.ui.connect.ConnectViewModel
import edu.saihs.touchsense.ui.alerts.AlertsScreen
import edu.saihs.touchsense.ui.alerts.AlertsViewModel
import edu.saihs.touchsense.ui.detail.AlertDetailScreen
import edu.saihs.touchsense.ui.developer.LiveDataScreen
import edu.saihs.touchsense.ui.developer.LiveDataViewModel
import edu.saihs.touchsense.ui.developer.SensorViewModel
import edu.saihs.touchsense.ui.developer.SensorViewScreen
import edu.saihs.touchsense.ui.home.HomeScreen
import edu.saihs.touchsense.ui.home.HomeViewModel
import edu.saihs.touchsense.ui.settings.AlertLevelsSheet
import edu.saihs.touchsense.ui.settings.DeveloperSheet
import edu.saihs.touchsense.ui.settings.DeviceInfoSheet
import edu.saihs.touchsense.ui.settings.LanguageSheet
import edu.saihs.touchsense.ui.settings.SettingsMenuSheet
import edu.saihs.touchsense.ui.settings.SettingsSheet
import edu.saihs.touchsense.ui.settings.StatusSheet
import edu.saihs.touchsense.ui.settings.VibrationSheet
import edu.saihs.touchsense.ui.settings.WifiSheet
import edu.saihs.touchsense.ui.settings.DeviceViewModel
import kotlinx.serialization.Serializable

@Serializable data object ConnectRoute : NavKey
@Serializable data object HomeRoute : NavKey
@Serializable data class AlertDetailRoute(val alertId: Long) : NavKey
@Serializable data object AlertsRoute : NavKey
@Serializable data object DeviceRoute : NavKey
@Serializable data object AlertLevelsRoute : NavKey
@Serializable data object SensorViewRoute : NavKey
@Serializable data object LiveDataRoute : NavKey

@Composable
private fun repository(): DeviceRepository =
    (LocalContext.current.applicationContext as TouchSenseApp).container.repository

@Composable
private inline fun <reified VM : androidx.lifecycle.ViewModel> repoViewModel(
    crossinline create: (DeviceRepository) -> VM,
): VM {
    val repo = repository()
    return viewModel(factory = viewModelFactory { initializer { create(repo) } })
}

@Composable
fun AppNavigation() {
    val context = LocalContext.current
    val deviceVm = repoViewModel { DeviceViewModel(it) }
    val device by deviceVm.device.collectAsStateWithLifecycle()
    val connection by deviceVm.connection.collectAsStateWithLifecycle()
    val status by deviceVm.status.collectAsStateWithLifecycle()
    val info by deviceVm.info.collectAsStateWithLifecycle()
    val userDisconnected by deviceVm.userDisconnected.collectAsStateWithLifecycle()
    val online = connection == ConnectionState.Connected

    val backStack = rememberNavBackStack(if (device == null) ConnectRoute else HomeRoute)
    var sheet by remember { mutableStateOf<SettingsSheet?>(null) }
    val snackbar = remember { SnackbarHostState() }

    // Choosing / forgetting a device swaps the whole flow.
    LaunchedEffect(device == null) {
        val root = if (device == null) ConnectRoute else HomeRoute
        if (backStack.firstOrNull() != root) {
            backStack.clear()
            backStack.add(root)
        }
        if (device != null) TouchSenseService.startIfReady(context)
        else sheet = null
    }
    // Snapshots come over Wi-Fi: once the device is on the hotspot, make sure we may reach it.
    val localNetLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) deviceVm.retrySnapshots()
    }
    val wifiUp = status?.wifiState == WifiState.CONNECTED
    LaunchedEffect(wifiUp) {
        if (wifiUp && context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            localNetLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
    }

    // Background service follows the user's Connect / Disconnect choice.
    LaunchedEffect(userDisconnected) { if (!userDisconnected) TouchSenseService.startIfReady(context) }
    val resources = LocalResources.current
    LaunchedEffect(Unit) { deviceVm.messages.collect { snackbar.showSnackbar(resources.getString(it)) } }
    LaunchedEffect(Unit) {
        deviceVm.undoable.collect { u ->
            val r = snackbar.showSnackbar(resources.getString(u.message), actionLabel = resources.getString(R.string.undo), duration = SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) u.undo()
        }
    }
    var confirmClearAll by remember { mutableStateOf(false) }
    if (confirmClearAll) {
        AlertDialog(
            onDismissRequest = { confirmClearAll = false },
            title = { Text(stringResource(R.string.clear_all_title)) },
            text = { Text(stringResource(R.string.clear_all_body)) },
            confirmButton = {
                TextButton(onClick = { confirmClearAll = false; deviceVm.clearHistory() }) { Text(stringResource(R.string.clear_all)) }
            },
            dismissButton = { TextButton(onClick = { confirmClearAll = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    fun open(route: NavKey) {
        sheet = null
        if (backStack.lastOrNull() != route) backStack.add(route)
    }
    // Tabs: Home is always the root, so Back from Alerts / Device returns Home.
    fun selectTab(tab: MainTab) {
        sheet = null
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        when (tab) {
            MainTab.HOME -> Unit
            MainTab.ALERTS -> backStack.add(AlertsRoute)
            MainTab.DEVICE -> backStack.add(DeviceRoute)
        }
    }
    val currentTab = when (backStack.lastOrNull()) {
        HomeRoute -> MainTab.HOME
        AlertsRoute -> MainTab.ALERTS
        DeviceRoute -> MainTab.DEVICE
        else -> null
    }
    val alertCount by remember { repoAlertsCount(context) }.collectAsStateWithLifecycle(0)

    // Every page draws its own header; the floating toolbar sits over the three main tabs.
    val systemBars = WindowInsets.systemBars.asPaddingValues()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets(0),
        snackbarHost = {
            SnackbarHost(snackbar, Modifier.padding(bottom = if (currentTab != null) 88.dp else 0.dp))
        },
    ) { padding ->
      Box(Modifier.fillMaxSize().padding(padding)) {
        // Room for the toolbar (64 dp + 16 dp gap) on tab pages; just the nav bar elsewhere.
        val pagePadding = PaddingValues(bottom = navBottom + if (currentTab != null) 96.dp else 0.dp)
        // Pages without their own header (setup, developer tools) still need the status bar inset.
        val barePadding = PaddingValues(top = systemBars.calculateTopPadding(), bottom = navBottom)
        NavDisplay(
            backStack = backStack,
            onBack = { backStack.removeLastOrNull() },
            transitionSpec = pushTransition(),
            popTransitionSpec = popTransition(),
            predictivePopTransitionSpec = predictivePopTransition(),
            entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
            ),
            entryProvider = entryProvider {
                entry<ConnectRoute> {
                    Page {
                        val vm = repoViewModel { ConnectViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        ConnectScreen(
                            state, vm::startScan, vm::stopScan, vm::select,
                            onOpenSettings = { sheet = SettingsSheet.MENU },
                            contentPadding = barePadding,
                        )
                    }
                }
                entry<HomeRoute> {
                    Page {
                        val modes = (LocalContext.current.applicationContext as TouchSenseApp).container.modeStore
                        val vm = repoViewModel { HomeViewModel(it, modes) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        HomeScreen(
                            state = state,
                            onModeChange = vm::setMode,
                            onAlertClick = { backStack.add(AlertDetailRoute(it.id)) },
                            onSeeAllAlerts = { selectTab(MainTab.ALERTS) },
                            onDeviceClick = { selectTab(MainTab.DEVICE) },
                            onReconnect = vm::reconnect,
                            contentPadding = pagePadding,
                        )
                    }
                }
                entry<AlertsRoute> {
                    Page {
                        val vm = repoViewModel { AlertsViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        AlertsScreen(
                            state,
                            onAlertClick = { backStack.add(AlertDetailRoute(it.id)) },
                            onDeleteAlert = { deviceVm.deleteAlert(it.id) },
                            onClearAll = { confirmClearAll = true },
                            contentPadding = pagePadding,
                        )
                    }
                }
                entry<DeviceRoute> {
                    Page {
                        DeviceScreen(
                            device, connection, status, info,
                            onConnect = deviceVm::connect,
                            // Drops the link and clears the chosen device, which swaps back to the device list.
                            onDisconnect = deviceVm::forget,
                            onOpenLevels = { open(AlertLevelsRoute) },
                            onOpenSheet = { sheet = it },
                            contentPadding = pagePadding,
                        )
                    }
                }
                entry<AlertLevelsRoute> {
                    Page {
                        AlertLevelsScreen(
                            connection, status,
                            onSave = deviceVm::setLevelsQuietly,
                            onBack = { backStack.removeLastOrNull() },
                            onOpenVibration = { sheet = SettingsSheet.VIBRATION },
                            contentPadding = pagePadding,
                        )
                    }
                }
                entry<AlertDetailRoute> { key ->
                    Page {
                        val repo = repository()
                        val alert by remember(key.alertId) { repo.alert(key.alertId) }.collectAsStateWithLifecycle(null)
                        AlertDetailScreen(
                            alert,
                            onBack = { backStack.removeLastOrNull() },
                            onDelete = {
                                backStack.removeLastOrNull()
                                deviceVm.deleteAlert(key.alertId)
                            },
                            status = status.takeIf { online },
                            contentPadding = pagePadding,
                        )
                    }
                }
                entry<SensorViewRoute> {
                    Page {
                        val vm = repoViewModel { SensorViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        BackHeader({ backStack.removeLastOrNull() }) {
                            SensorViewScreen(
                                state, status, vm::togglePause,
                                onSetUpWifi = { sheet = SettingsSheet.WIFI },
                                contentPadding = PaddingValues(bottom = navBottom),
                            )
                        }
                    }
                }
                entry<LiveDataRoute> {
                    Page {
                        val vm = repoViewModel { LiveDataViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        BackHeader({ backStack.removeLastOrNull() }) {
                            LiveDataScreen(state, contentPadding = PaddingValues(bottom = navBottom))
                        }
                    }
                }
            },
        )
        AnimatedVisibility(
            visible = currentTab != null,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
        ) {
            FloatingNavToolbar(currentTab ?: MainTab.HOME, alertCount, ::selectTab)
        }
      }
    }

    val close = { sheet = null }
    when (sheet) {
        SettingsSheet.MENU -> SettingsMenuSheet(
            device, connection, status, onOpen = { sheet = it }, onDismiss = close,
            languageOnly = backStack.lastOrNull() == ConnectRoute,
        )
        SettingsSheet.STATUS -> StatusSheet(
            device, connection, status, info, userDisconnected, onOpen = { sheet = it },
            // Same as Settings > Device: drops the link and returns to the device list.
            onDisconnect = deviceVm::forget,
            onDismiss = close,
        )
        SettingsSheet.LEVELS -> AlertLevelsSheet(connection, status, deviceVm::setLevels, onDismiss = close)
        SettingsSheet.VIBRATION -> VibrationSheet(
            connection, status, deviceVm::setMotor, deviceVm::selfTest,
            onOpenLevels = { open(AlertLevelsRoute) }, onDismiss = close,
        )
        SettingsSheet.WIFI -> WifiSheet(
            connection, status, info?.savedSsid, deviceVm::setWifi, deviceVm::clearWifi, onDismiss = close,
        )
        SettingsSheet.DEVICE -> DeviceInfoSheet(
            device, connection, status,
            onConnect = deviceVm::connect,
            // Drops the link and clears the chosen device, which swaps back to the device list.
            onDisconnect = deviceVm::forget,
            onClearHistory = { sheet = null; confirmClearAll = true },
            onDismiss = close,
        )
        SettingsSheet.LANGUAGE -> LanguageSheet(onDismiss = close)
        SettingsSheet.DEVELOPER -> DeveloperSheet(
            onSensorView = { open(SensorViewRoute) },
            onLiveData = { open(LiveDataRoute) },
            onDismiss = close,
        )
        null -> Unit
    }
}

/** Back button above a page that has no header of its own (developer tools). */
@Composable
private fun BackHeader(onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        CircleIconButton(
            Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.cd_back), onBack,
            Modifier.padding(start = 20.dp, top = 12.dp),
        )
        content()
    }
}

/** Alerts from the last 24 hours, for the badge on the Alerts tab (the app doesn't track "read" yet). */
private fun repoAlertsCount(context: android.content.Context) =
    (context.applicationContext as TouchSenseApp).container.repository.alerts
        .let { flow ->
            kotlinx.coroutines.flow.flow {
                flow.collect { list ->
                    val since = System.currentTimeMillis() - 24L * 60 * 60 * 1000
                    emit(list.count { it.timestampMillis >= since })
                }
            }
        }
