package com.example.lightrhythm

import android.os.Bundle
import androidx.activity.viewModels
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import com.example.lightrhythm.ui.theme.LightRhythmTheme
import com.example.lightrhythm.ui.theme.enableRhythmEdgeToEdge

class MainActivity : ComponentActivity() {
    private val photoModel: PhotoViewModel by viewModels()
    private val updateModel: AppUpdateViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableRhythmEdgeToEdge()
        setContent {
            LightRhythmTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
                    PhotoImportRoute(photoModel, Modifier.padding(padding)) {
                        if (BuildConfig.APPLICATION_ID == UPDATABLE_APPLICATION_ID) {
                            AppUpdateAction(updateModel)
                        }
                    }
                }
            }
        }
    }
}
