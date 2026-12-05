package com.example.lightrhythm.remote

internal data class PixelSize(val width: Int, val height: Int)

/**
 * Reads the frame size out of a JPEG's SOF segment.
 *
 * The cloud clients must ask for an output size that matches the photo, otherwise the returned
 * preview would be stretched. Reading the header keeps that knowledge inside the client without
 * widening the [RemoteRepairClient] contract or touching the processor.
 */
internal object JpegSize {

    fun parse(jpeg: ByteArray): PixelSize? {
        if (jpeg.size < 4 || u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8) return null

        var index = 2
        while (index + 3 < jpeg.size) {
            if (u8(jpeg, index) != 0xFF) {
                index++
                continue
            }
            val marker = u8(jpeg, index + 1)
            if (marker == 0xFF) {
                index++
                continue
            }
            index += 2
            // Standalone markers carry no length field.
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (marker == 0xD9 || marker == 0xDA) return null
            if (index + 2 > jpeg.size) return null

            val length = (u8(jpeg, index) shl 8) or u8(jpeg, index + 1)
            if (length < 2) return null

            val isStartOfFrame = marker in 0xC0..0xCF &&
                marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isStartOfFrame) {
                if (index + 7 > jpeg.size) return null
                val height = (u8(jpeg, index + 3) shl 8) or u8(jpeg, index + 4)
                val width = (u8(jpeg, index + 5) shl 8) or u8(jpeg, index + 6)
                return if (width > 0 && height > 0) PixelSize(width, height) else null
            }
            index += length
        }
        return null
    }

    private fun u8(bytes: ByteArray, index: Int): Int = bytes[index].toInt() and 0xFF
}
