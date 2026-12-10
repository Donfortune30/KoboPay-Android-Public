package com.kobopay.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.kobopay.app.ui.KoboPayApp
import com.kobopay.app.ui.theme.KoboPayTheme

/**
 * Single-activity host for the KoboPay Compose UI.
 *
 * Phase 2 adds secure sandbox authentication; no real-money features exist.
 */
class MainActivity : ComponentActivity() {

    private val container by lazy { AppContainer(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            KoboPayTheme {
                KoboPayApp(container = container)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Handles expiry while the app was backgrounded.
        container.sessionManager.purgeExpired()
    }
}