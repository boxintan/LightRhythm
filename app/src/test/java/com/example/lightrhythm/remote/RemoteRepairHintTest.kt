package com.example.lightrhythm.remote

import com.example.lightrhythm.model.BandingResult
import com.example.lightrhythm.model.BandingStatus
import com.example.lightrhythm.model.ColorBandingEvidence
import com.example.lightrhythm.model.ColorChannelEvidence
import com.example.lightrhythm.model.ColorDetectionConfig
import com.example.lightrhythm.model.DetectionConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRepairHintTest {

    @Test
    fun luminanceDetectionBecomesALuminanceHint() {
        val hint = RemoteRepairHint.from(detection(BandingStatus.SUSPECTED, period = 32))!!

        assertEquals(RemoteRepairHint.Kind.LUMINANCE, hint.kind)
        assertEquals(32, hint.periodRows)
        assertTrue(hint.channels.isEmpty())
        assertTrue(hint.chineseDescription.contains("明暗"))
        assertTrue(hint.chineseDescription.contains("32 行"))
    }

    @Test
    fun colourOnlyDetectionBecomesAColourHintWithItsChannels() {
        val hint = RemoteRepairHint.from(
            detection(BandingStatus.NO_CLEAR_PERIODICITY, colourSuspected = true, colourPeriod = 391),
        )!!

        assertEquals(RemoteRepairHint.Kind.COLOR, hint.kind)
        assertEquals(391, hint.periodRows)
        assertEquals(listOf("R-G", "B-G"), hint.channels)
        assertTrue(hint.chineseDescription.contains("彩色"))
        assertTrue(hint.chineseDescription.contains("R-G 和 B-G"))
        assertTrue(hint.chineseDescription.contains("391"))
    }

    @Test
    fun anythingSuspectedTogetherIsMixed() {
        val hint = RemoteRepairHint.from(
            detection(BandingStatus.SUSPECTED, period = 48, colourSuspected = true),
        )!!

        assertEquals(RemoteRepairHint.Kind.MIXED, hint.kind)
        assertEquals(48, hint.periodRows)
    }

    @Test
    fun aLuminancePeriodWinsOverTheColourPeriod() {
        val hint = RemoteRepairHint.from(
            detection(BandingStatus.SUSPECTED, period = 48, colourSuspected = true, colourPeriod = 400),
        )!!

        assertEquals(48, hint.periodRows)
    }

    @Test
    fun reportsWithoutSuspicionProduceNoHint() {
        assertNull(RemoteRepairHint.from(detection(BandingStatus.NO_CLEAR_PERIODICITY)))
        assertNull(RemoteRepairHint.from(detection(BandingStatus.LOW_AMPLITUDE, period = 32)))
        assertNull(RemoteRepairHint.from(detection(BandingStatus.INCONSISTENT_REGIONS, period = 32)))
        assertNull(RemoteRepairHint.from(detection(BandingStatus.INSUFFICIENT_DATA)))
    }

    @Test
    fun colourEvidenceWithoutASuspectedChannelProducesNoHint() {
        val result = detection(BandingStatus.NO_CLEAR_PERIODICITY, colourSuspected = true).let {
            it.copy(
                colorEvidence = it.colorEvidence!!.copy(
                    channels = it.colorEvidence.channels.map { channel ->
                        channel.copy(status = BandingStatus.LOW_AMPLITUDE)
                    },
                ),
            )
        }

        assertNull(RemoteRepairHint.from(result))
    }

    @Test
    fun anUnknownPeriodIsSimplyOmittedFromTheDescription() {
        val hint = RemoteRepairHint.from(detection(BandingStatus.SUSPECTED))!!

        assertNull(hint.periodRows)
        assertFalse(hint.chineseDescription.contains("~"))
    }

    @Test
    fun thePromptCarriesTheMeasurementAndKeepsTheContentRule() {
        val hint = RemoteRepairHint.from(detection(BandingStatus.SUSPECTED, period = 32))!!

        val prompt = RemoteRepairConfig().promptFor(hint)

        assertTrue("the edit task must be stated first", prompt.contains("这是一张需要修复的照片"))
        assertTrue(prompt.contains("不要描述、识别或分析"))
        assertTrue("the content rule must survive", prompt.contains("保持不变"))
        assertTrue("A's measurement must reach the model", prompt.contains("32 行"))
        assertTrue(prompt.contains("不要保留任何条纹"))
    }

    private fun detection(
        status: BandingStatus,
        period: Int? = null,
        colourSuspected: Boolean = false,
        colourPeriod: Int? = null,
    ): BandingResult = BandingResult(
        imageWidth = 1080,
        imageHeight = 1440,
        status = status,
        score = 0.8,
        candidatePeriodRows = period,
        rmsAmplitude = 3.0,
        autocorrelation = 0.8,
        regionSupport = 1.0,
        rowLuminance = emptyList(),
        rowTrend = emptyList(),
        rowResidual = emptyList(),
        candidateRowOffsets = emptyList(),
        regions = emptyList(),
        config = DetectionConfig(),
        colorEvidence = if (colourSuspected) {
            ColorBandingEvidence(
                channels = listOf("R-G", "B-G").map { channel ->
                    ColorChannelEvidence(
                        channel = channel,
                        status = BandingStatus.SUSPECTED,
                        candidatePeriodRows = colourPeriod,
                        score = 0.9,
                        rmsAmplitude = 2.5,
                        autocorrelation = 0.8,
                        regionSupport = 1.0,
                        regions = emptyList(),
                    )
                },
                config = ColorDetectionConfig(),
                luminanceStatus = status,
            )
        } else {
            null
        },
    )
}
