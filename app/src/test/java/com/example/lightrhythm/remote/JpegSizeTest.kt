package com.example.lightrhythm.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JpegSizeTest {

    @Test
    fun readsWidthAndHeightFromTheStartOfFrameSegment() {
        val jpeg = jpegWithSize(width = 32, height = 16)

        assertEquals(PixelSize(32, 16), JpegSize.parse(jpeg))
    }

    @Test
    fun skipsMetadataSegmentsBeforeTheFrameHeader() {
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0,
            1, 1, 0, 0, 1, 0, 1, 0, 0,
        )
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + frame(width = 1080, height = 1920)

        assertEquals(PixelSize(1080, 1920), JpegSize.parse(jpeg))
    }

    @Test
    fun rejectsNonJpegInput() {
        assertNull(JpegSize.parse(byteArrayOf(1, 2, 3, 4)))
        assertNull(JpegSize.parse(ByteArray(0)))
        assertNull(JpegSize.parse("%PDF".toByteArray()))
    }

    @Test
    fun rejectsATruncatedHeader() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11)

        assertNull(JpegSize.parse(jpeg))
    }

    private fun jpegWithSize(width: Int, height: Int): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + frame(width, height) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())

    /** A minimal SOF0 segment carrying only the fields the parser reads. */
    private fun frame(width: Int, height: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08,
        (height ushr 8).toByte(), height.toByte(),
        (width ushr 8).toByte(), width.toByte(),
        0x03, 0x01, 0x22, 0x00, 0x02, 0x11, 0x01, 0x03, 0x11, 0x01,
    )
}
