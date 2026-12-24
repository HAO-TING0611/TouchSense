package edu.saihs.touchsense

import android.app.Application
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.data.AppDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual dependency container; lives as long as the process. */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database = AppDatabase.create(app)
    val repository = DeviceRepository(app, database.alertDao(), appScope)
}

class TouchSenseApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
