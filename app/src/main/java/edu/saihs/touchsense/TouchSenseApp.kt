package edu.saihs.touchsense

import android.app.Application
import edu.saihs.touchsense.ble.BleClient
import edu.saihs.touchsense.ble.DeviceRepository
import edu.saihs.touchsense.ble.SnapshotClient
import edu.saihs.touchsense.data.AppDatabase
import edu.saihs.touchsense.data.ModeStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Manual dependency container; lives as long as the process. */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database = AppDatabase.create(app)
    val bleClient = BleClient(app)
    val snapshotClient = SnapshotClient(app)
    val repository = DeviceRepository(app, bleClient, database.alertDao(), appScope, snapshotClient)
    val modeStore = ModeStore(app)
}

class TouchSenseApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
