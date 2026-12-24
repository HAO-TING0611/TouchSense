package edu.saihs.touchsense.ui.nav

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import edu.saihs.touchsense.AppContainer
import edu.saihs.touchsense.R
import edu.saihs.touchsense.TouchSenseApp
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.TouchSenseService
import edu.saihs.touchsense.ui.alerts.AlertsScreen
import edu.saihs.touchsense.ui.alerts.AlertsViewModel
import edu.saihs.touchsense.ui.components.BAR_SIZE
import edu.saihs.touchsense.ui.components.BarShade
import edu.saihs.touchsense.ui.components.FloatingBar
import edu.saihs.touchsense.ui.components.MainTab
import edu.saihs.touchsense.ui.components.isWide
import edu.saihs.touchsense.ui.connect.ConnectScreen
import edu.saihs.touchsense.ui.detail.AlertDetailScreen
import edu.saihs.touchsense.ui.developer.HardwareCheckScreen
import edu.saihs.touchsense.ui.developer.HardwareCheckViewModel
import edu.saihs.touchsense.ui.developer.LiveDataScreen
import edu.saihs.touchsense.ui.developer.LiveDataViewModel
import edu.saihs.touchsense.ui.developer.SensorViewModel
import edu.saihs.touchsense.ui.developer.SensorViewScreen
import edu.saihs.touchsense.ui.device.AlertLevelsScreen
import edu.saihs.touchsense.ui.device.DeviceScreen
import edu.saihs.touchsense.ui.glove.GloveScreen
import edu.saihs.touchsense.ui.glove.GloveViewModel
import edu.saihs.touchsense.ui.glove.motorsNow
import edu.saihs.touchsense.ui.home.HomeScreen
import edu.saihs.touchsense.ui.home.HomeViewModel
import edu.saihs.touchsense.ui.settings.DeveloperSheet
import edu.saihs.touchsense.ui.settings.DeviceViewModel
import edu.saihs.touchsense.ui.settings.GraspSheet
import edu.saihs.touchsense.ui.settings.LanguageSheet
import edu.saihs.touchsense.ui.settings.LocalSnackbar
import edu.saihs.touchsense.ui.settings.SettingsSheet
import edu.saihs.touchsense.ui.settings.VibrationSheet
import edu.saihs.touchsense.ui.settings.WifiSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.Serializable

@Serializable data object ConnectRoute : NavKey
@Serializable data object HomeRoute : NavKey
@Serializable data class AlertDetailRoute(val alertId: Long) : NavKey
/** [pulledUp]: with a swipe on Home, so it comes from below. */
@Serializable data class AlertsRoute(val pulledUp: Boolean = false) : NavKey
@Serializable data object DeviceRoute : NavKey
@Serializable data object AlertLevelsRoute : NavKey
@Serializable data object SensorViewRoute : NavKey
/** The glove's picture in large; [details]: with the numbers for developers. */
@Serializable data class GloveRoute(val details: Boolean) : NavKey
@Serializable data object LiveDataRoute : NavKey
@Serializable data object HardwareCheckRoute : NavKey

@Composable
private fun container(): AppContainer = (LocalContext.current.applicationContext as TouchSenseApp).container

@Composable
private fun repository(): DeviceRepository = container().repository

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
    val online = connection == ConnectionState.Connected

    val backStack = rememberNavBackStack(if (device == null) ConnectRoute else HomeRoute)
    var sheet by rememberSaveable { mutableStateOf<SettingsSheet?>(null) }
    val snackbar = remember { SnackbarHostState() }

    // Choosing / forgetting a device swaps the whole flow.
    LaunchedEffect(device == null) {
        val root = if (device == null) ConnectRoute else HomeRoute
        if (backStack.firstOrNull() != root) {
            backStack.clear()
            backStack.add(root)
        }
        if (device != null) TouchSenseService.startIfReady(context)
    }
    val resources = LocalResources.current
    LaunchedEffect(Unit) { deviceVm.messages.collectLatest { snackbar.showSnackbar(resources.getString(it)) } }
    LaunchedEffect(Unit) { snackbar.offerUndo(deviceVm.undoable, resources::getString) }
    var confirmClearAll by rememberSaveable { mutableStateOf(false) }
    if (confirmClearAll) ClearAllDialog(deviceVm::clearHistory, onDismiss = { confirmClearAll = false })

    fun open(route: NavKey) {
        sheet = null
        if (backStack.lastOrNull() != route) backStack.add(route)
    }
    val back: () -> Unit = { backStack.back() }
    val currentTab = tabOf(backStack.lastOrNull())

    // The alerts on Home stay spread out while one of them is open, and are folded again once another tab has covered them.
    var alertsSpread by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(currentTab) {
        if (currentTab == MainTab.ALERTS || currentTab == MainTab.DEVICE) {
            delay(200)
            alertsSpread = false
        }
    }

    // Every page draws its own top line. The bar with the three tabs floats over their pages, which leave room for it.
    val wide = isWide()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val lift = navBottom + BAR_GAP
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        contentWindowInsets = WindowInsets(0),
        // An open sheet covers this place and shows the messages itself.
        snackbarHost = { if (sheet == null) SnackbarHost(snackbar, Modifier.padding(bottom = if (currentTab != null && !wide) lift + BAR_SIZE else navBottom)) },
    ) { padding ->
      Box(Modifier.fillMaxSize().padding(padding).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        val tabPadding = if (wide) PaddingValues(start = BAR_GAP + BAR_SIZE, bottom = navBottom + BAR_GAP) else PaddingValues(bottom = lift + BAR_SIZE + BAR_GAP)
        val pagePadding = PaddingValues(bottom = navBottom + BAR_GAP)
        NavDisplay(
            backStack = backStack,
            onBack = back,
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
                        ConnectScreen(
                            onSelect = deviceVm::select,
                            onOtherWay = { sheet = SettingsSheet.WIFI },
                            onOpenLanguage = { sheet = SettingsSheet.LANGUAGE },
                            contentPadding = pagePadding,
                        )
                    }
                }
                entry<HomeRoute> {
                    Page {
                        val app = container()
                        val vm = repoViewModel { HomeViewModel(it, app.glove, app.liveFusion) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        val video by vm.video.collectAsStateWithLifecycle()
                        HomeScreen(
                            state, alertsSpread, video, vm.distance, vm.lens,
                            onSwitch = deviceVm::setFunction,
                            onOpenPicture = { open(GloveRoute(details = false)) },
                            onShowPicture = vm::showPicture,
                            onSpreadAlerts = { alertsSpread = it },
                            onAlertsSeen = vm::alertsSeen,
                            onAlertClick = { open(AlertDetailRoute(it.id)) },
                            onSeeAllAlerts = { backStack.select(MainTab.ALERTS, pulledUp = true) },
                            onDeviceClick = { backStack.select(MainTab.DEVICE) },
                            onReconnect = vm::reconnect,
                            contentPadding = tabPadding,
                        )
                    }
                }
                entry<AlertsRoute>(metadata = { if (it.pulledUp) fromBelow() else emptyMap() }) {
                    Page {
                        val vm = repoViewModel { AlertsViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        AlertsScreen(
                            // Only the empty page lists the limits; with alerts on it, it must not be drawn again for each reading.
                            state, if (online && state.count == 0) status else null,
                            onSeen = vm::seen,
                            onAlertClick = { open(AlertDetailRoute(it.id)) },
                            onDeleteAlert = { deviceVm.deleteAlert(it.id) },
                            onClearAll = { confirmClearAll = true },
                            contentPadding = tabPadding,
                        )
                    }
                }
                entry<DeviceRoute> {
                    Page {
                        val g by container().glove.collectAsStateWithLifecycle()
                        val signal by deviceVm.signal.collectAsStateWithLifecycle()
                        DeviceScreen(
                            g, signal, device,
                            onConnect = deviceVm::connect,
                            // Drops the link and forgets the glove, which leads back to the setup page.
                            onDisconnect = deviceVm::forget,
                            onOpenLevels = { open(AlertLevelsRoute) },
                            onOpenSheet = { sheet = it },
                            contentPadding = tabPadding,
                        )
                    }
                }
                entry<AlertLevelsRoute> {
                    Page {
                        val levels by deviceVm.levels.collectAsStateWithLifecycle()
                        AlertLevelsScreen(levels, status, onChange = deviceVm::setLevels, onBack = back, contentPadding = pagePadding)
                    }
                }
                entry<AlertDetailRoute> { key ->
                    Page {
                        val repo = repository()
                        val alert by remember(key.alertId) { repo.history.alert(key.alertId) }.collectAsStateWithLifecycle(null)
                        AlertDetailScreen(alert, back, onDelete = { back(); deviceVm.deleteAlert(key.alertId) }, contentPadding = pagePadding)
                    }
                }
                entry<GloveRoute> { key ->
                    Page {
                        val app = container()
                        val vm = repoViewModel { GloveViewModel(it, app.glove, app.liveFusion) }
                        GloveScreen(vm, key.details, back, pagePadding)
                    }
                }
                entry<SensorViewRoute> {
                    Page {
                        val vm = repoViewModel { SensorViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        SensorViewScreen(state, vm::togglePause, back, pagePadding)
                    }
                }
                entry<LiveDataRoute> {
                    Page {
                        val vm = repoViewModel { LiveDataViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        LiveDataScreen(state, back, pagePadding)
                    }
                }
                entry<HardwareCheckRoute> {
                    Page {
                        val vm = repoViewModel { HardwareCheckViewModel(it) }
                        val state by vm.state.collectAsStateWithLifecycle()
                        HardwareCheckScreen(state, online, vm::start, vm::testMotor, back, pagePadding)
                    }
                }
            },
        )
        if (!wide) AnimatedVisibility(currentTab != null, Modifier.align(Alignment.BottomCenter), fadeIn(), fadeOut()) { BarShade(Modifier.height(lift + BAR_SIZE + 24.dp)) }
        AnimatedVisibility(
            visible = currentTab != null,
            enter = fadeIn() + if (wide) slideInHorizontally { -it } else slideInVertically { it },
            exit = fadeOut() + if (wide) slideOutHorizontally { -it } else slideOutVertically { it },
            modifier = if (wide) Modifier.align(Alignment.CenterStart).padding(start = BAR_GAP) else Modifier.align(Alignment.BottomCenter).padding(bottom = lift),
        ) {
            FloatingBar(backStack.tab, { backStack.select(it) })
        }
      }
    }

    sheet?.let { CompositionLocalProvider(LocalSnackbar provides snackbar) { OpenSheet(it, deviceVm, ::open, onDismiss = { sheet = null }) } }
}

/** The settings sheet that is open. It reads the glove's state itself, so that a new reading does not run all of [AppNavigation] again. */
@Composable
private fun OpenSheet(sheet: SettingsSheet, vm: DeviceViewModel, open: (NavKey) -> Unit, onDismiss: () -> Unit) {
    val status by vm.status.collectAsStateWithLifecycle()
    val last by vm.lastStatus.collectAsStateWithLifecycle()
    val connected = status != null
    when (sheet) {
        SettingsSheet.VIBRATION -> {
            val g by container().glove.collectAsStateWithLifecycle()
            val tried by vm.triedMotor.collectAsStateWithLifecycle(null)
            VibrationSheet(status ?: last, connected, motorsNow(g) + setOfNotNull(tried), vm::setMotor, vm::setStrength, vm::setBuzzer, vm::selfTest, onTestOne = { open(HardwareCheckRoute) }, onDismiss)
        }
        SettingsSheet.GRASP -> GraspSheet(status ?: last, connected, vm::setNearDistance, onDismiss)
        SettingsSheet.WIFI -> {
            val connection by vm.connection.collectAsStateWithLifecycle()
            val device by vm.device.collectAsStateWithLifecycle()
            val signal by vm.signal.collectAsStateWithLifecycle()
            WifiSheet(device, connection, signal, vm::signalTrace, vm::drops, onSelect = vm::select, onDismiss)
        }
        SettingsSheet.LANGUAGE -> LanguageSheet(onDismiss)
        SettingsSheet.DEVELOPER -> DeveloperSheet(
            onSensorView = { open(SensorViewRoute) },
            onGloveView = { open(GloveRoute(details = true)) },
            onLiveData = { open(LiveDataRoute) },
            onHardwareCheck = { open(HardwareCheckRoute) },
            onDismiss,
        )
    }
}

@Composable
private fun ClearAllDialog(onClear: () -> Unit, onDismiss: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.clear_all_title)) },
    text = { Text(stringResource(R.string.clear_all_body)) },
    confirmButton = { TextButton(onClick = { onDismiss(); onClear() }) { Text(stringResource(R.string.clear_all)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
)

/** Offers Undo for each of the [deletions]. A newer one takes the place of the one before, so that Undo always brings back what was deleted last. */
internal suspend fun SnackbarHostState.offerUndo(deletions: Flow<DeviceViewModel.Undoable>, text: (Int) -> String) = deletions.collectLatest {
    val answer = showSnackbar(text(it.message), actionLabel = text(R.string.undo), duration = SnackbarDuration.Short)
    if (answer == SnackbarResult.ActionPerformed) it.undo()
}

/** Around the floating bar. */
private val BAR_GAP = 12.dp
