package edu.saihs.touchsense

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import edu.saihs.touchsense.link.TouchSenseService
import edu.saihs.touchsense.ui.nav.AppNavigation
import edu.saihs.touchsense.ui.theme.TouchSenseTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            TouchSenseTheme {
                AppNavigation()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Reconnect to the saved device (no-op until one is chosen and permission is granted).
        TouchSenseService.startIfReady(this)
    }
}
