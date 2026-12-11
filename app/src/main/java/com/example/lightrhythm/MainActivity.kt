package com.example.lightrhythm

import android.os.Bundle
import androidx.activity.viewModels
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.lightrhythm.camera.developerCameraMode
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
                var showSettings by rememberSaveable { mutableStateOf(false) }
                var developerMode by rememberSaveable { mutableStateOf(developerCameraMode) }
                Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
                    PhotoImportRoute(photoModel, Modifier.padding(padding)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isUpdatableBuild) AppUpdateAction(updateModel)
                            TextButton(onClick = { showSettings = true }) { Text("设置") }
                        }
                    }
                }
                if (showSettings) {
                    AlertDialog(
                        onDismissRequest = { showSettings = false },
                        title = { Text("拍摄设置") },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("开发者模式")
                                    Text("在取景时显示检测提示和调试控件。")
                                }
                                Switch(
                                    checked = developerMode,
                                    modifier = Modifier.semantics { contentDescription = "开发者模式" },
                                    onCheckedChange = {
                                        developerMode = it
                                        developerCameraMode = it
                                    },
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showSettings = false }) { Text("完成") }
                        },
                    )
                }
            }
        }
    }
}
