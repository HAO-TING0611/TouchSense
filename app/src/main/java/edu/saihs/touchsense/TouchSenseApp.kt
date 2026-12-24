package edu.saihs.touchsense

import android.app.Application
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.data.AppDatabase
import edu.saihs.touchsense.ui.glove.GloveState
import edu.saihs.touchsense.ui.glove.LiveFusion
import edu.saihs.touchsense.ui.glove.gloveState
import edu.saihs.touchsense.ui.glove.loadFusionCalibration
import edu.saihs.touchsense.ui.glove.loadGloveModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Manual dependency container; lives as long as the process. */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database = AppDatabase.create(app)
    val repository = DeviceRepository(app, database.alertDao(), appScope)
    /** One for all screens: a page that opens starts with what the last one showed, not with "not connected". */
    val glove: StateFlow<GloveState> = repository.gloveState().stateIn(appScope, SharingStarted.WhileSubscribed(5_000), GloveState())
    /** One for all screens, so that they use the same calibration. */
    val liveFusion by lazy { LiveFusion(repository, loadFusionCalibration(app)) }
    /** Read when a screen shows it for the first time. */
    val gloveModel = appScope.async(Dispatchers.IO, CoroutineStart.LAZY) { loadGloveModel(app) }

    init {
        // The calibration is a file: read it before Home asks for it on the thread that draws.
        appScope.launch(Dispatchers.IO) { liveFusion }
    }
}

class TouchSenseApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
