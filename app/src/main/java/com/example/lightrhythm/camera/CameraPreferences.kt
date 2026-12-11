package com.example.lightrhythm.camera

import android.content.Context

internal var Context.developerCameraMode: Boolean
    get() = getSharedPreferences("camera_settings", Context.MODE_PRIVATE)
        .getBoolean("developer_mode", false)
    set(value) {
        getSharedPreferences("camera_settings", Context.MODE_PRIVATE)
            .edit().putBoolean("developer_mode", value).apply()
    }
