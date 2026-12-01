package com.zorzi.papote

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** The settings screen. Every time it comes back, it switches the service back on if it can. */
class MainActivity : ComponentActivity() {
    /** Bumped on every resume, so the setup checks are read again. */
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        setContent {
            PapoteTheme {
                SettingsScreen(prefs, resumes)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The service may still be binding (just after install.sh, for one): read the checks again once settled.
        ServiceSwitch.ensureOn(this) { resumes++ }
        Watchdog.schedule(this)
        resumes++
    }
}
