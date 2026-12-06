package com.example.lightrhythm.remote

import java.util.Base64

/** Shared `data:` URI encoding for providers that take the image inline. */
internal object ImageDataUri {
    fun jpeg(jpeg: ByteArray): String =
        "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
}
