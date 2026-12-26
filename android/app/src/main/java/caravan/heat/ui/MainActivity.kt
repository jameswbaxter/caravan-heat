package caravan.heat.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import caravan.heat.ble.Found
import caravan.heat.run.Heat
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val heat by lazy { Heat.get(this) }
    private var notices by mutableStateOf(listOf<Notice>())
    private var found by mutableStateOf<List<Found>?>(null)
    private var finding by mutableStateOf(false)

    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        ask.launch(if (Build.VERSION.SDK_INT >= 33) Heat.PERMISSIONS + android.Manifest.permission.POST_NOTIFICATIONS else Heat.PERMISSIONS)
        setContent {
            val view by heat.view.collectAsStateWithLifecycle()
            HeatTheme { Shell(view, notices, found, finding, heat::act, heat::change, ::find) }
        }
    }

    override fun onStart() {
        super.onStart()
        heat.visible = true
        refresh()
    }

    override fun onStop() {
        super.onStop()
        heat.visible = false
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        notices = notices()
        if (Heat.permitted(this)) heat.kick()
    }

    private fun find() {
        if (finding || !Heat.permitted(this)) return refresh()
        lifecycleScope.launch {
            finding = true
            found = runCatching { heat.radio.find() }.getOrDefault(emptyList())
            finding = false
        }
    }

    @SuppressLint("BatteryLife") // A sideloaded app that has to run a heater overnight.
    private fun notices() = buildList {
        val here = Uri.parse("package:$packageName")
        if (!Heat.permitted(this@MainActivity)) {
            add(Notice("Allow Nearby devices so the app can reach the heater and thermometer.", "Open settings") {
                startActivity(Intent(ACTION_APPLICATION_DETAILS_SETTINGS, here))
            })
        } else if (!heat.radio.isOn) add(Notice("Bluetooth is off. The app can't control the heater.", null) {})
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            add(Notice("Android may stop this app overnight. Allow it to run without battery limits.", "Allow") {
                startActivity(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, here))
            })
        }
    }
}
