package com.styx.app

import android.app.Activity
import android.net.VpnService
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.styx.app.state.AppController
import com.styx.app.ui.StyxApp
import com.styx.app.ui.StyxTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val controller: AppController = viewModel(
                factory = object : ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        require(modelClass.isAssignableFrom(AppController::class.java)) {
                            "Unknown ViewModel class: ${modelClass.name}"
                        }
                        return AppController(applicationContext) as T
                    }
                },
            )

            // VPN consent: the controller flags when a connect needs the system
            // dialog; launch it here and report the result back.
            val vpnPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult(),
            ) { result ->
                controller.onVpnPermissionResult(result.resultCode == Activity.RESULT_OK)
            }
            val vpnPermissionNeeded by controller.vpnPermissionNeeded.collectAsState()
            LaunchedEffect(vpnPermissionNeeded) {
                if (vpnPermissionNeeded) {
                    val intent = VpnService.prepare(this@MainActivity)
                    if (intent != null) {
                        vpnPermissionLauncher.launch(intent)
                    } else {
                        controller.onVpnPermissionResult(true)
                    }
                }
            }

            val settings by controller.settings.collectAsState()
            StyxTheme(settings = settings) {
                StyxApp(controller)
            }
        }
    }
}
