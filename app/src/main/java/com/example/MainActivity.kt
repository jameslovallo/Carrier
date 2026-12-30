package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.ai.configureAppCheck
import com.example.ui.navigation.DayfeedNavHost
import com.example.ui.theme.DayfeedTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge()
        val appContainer = (application as DayfeedApplication).container
        setContent {
            DayfeedTheme {
                DayfeedNavHost(appContainer = appContainer)
            }
        }
    }
}
