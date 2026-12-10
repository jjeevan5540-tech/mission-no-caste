package com.vervenest.mnc

import android.os.Bundle
import java.io.File
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vervenest.mnc.ui.MissionDashboardScreen
import com.vervenest.mnc.ui.MissionViewModel
import com.vervenest.mnc.ui.theme.MyApplicationTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureWebViewCacheDirs()
        enableEdgeToEdge()
        setContent {
            val viewModel: MissionViewModel = viewModel()
            MyApplicationTheme {
                MissionDashboardScreen(viewModel = viewModel)
            }
        }
    }

    private fun ensureWebViewCacheDirs() {
        try {
            val cacheBase = File(cacheDir, "WebView/Default/HTTP Cache/Code Cache")
            File(cacheBase, "wasm").mkdirs()
            File(cacheBase, "js").mkdirs()
        } catch (_: Exception) {
            // Best effort cache directory setup
        }
    }
}
