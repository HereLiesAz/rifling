package com.azzahid.jezail

import android.graphics.Color
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import com.azzahid.jezail.ui.app.RiflingApp
import com.azzahid.jezail.ui.design.RiflingTheme
import com.azzahid.jezail.ui.viewmodels.BridgeViewModel
import com.azzahid.jezail.ui.viewmodels.SettingsViewModel

/**
 * The one activity. It draws edge to edge under the dark theme, hosts [RiflingApp] and, when it comes back to the foreground, asks the
 * state holders that read the outside world to read it again. The bridge service needs no binding: it reports on
 * `HttpServerService.reports`.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The UI is dark in every system mode; without explicit styles Android would draw dark status and navigation icons on it by day.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            RiflingTheme(onViolation = { Log.w("Convey", it) }) {
                RiflingApp()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val provider = ViewModelProvider(this)
        provider[BridgeViewModel::class.java].refresh()
        provider[SettingsViewModel::class.java].refresh()
    }
}
