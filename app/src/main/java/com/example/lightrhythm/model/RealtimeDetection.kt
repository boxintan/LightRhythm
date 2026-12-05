package com.example.lightrhythm.model

import java.nio.ByteBuffer

/** Half-open bounds in the unrotated input Y plane, never in PreviewView coordinates. */
data class FrameRegion(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** ROWS means modulation along sensor-buffer y; COLUMNS means modulation along x. */
enum class FrameStripeAxis { ROWS, COLUMNS }

/**
 * Borrowed, read-only-for-the-duration-of-analyze Y plane. No camera/Bitmap dependency.
 * Pixel (0,0) starts at buffer.position(); buffer.limit() must include the last active pixel.
 * Caller owns the buffer and must keep it alive and unchanged until analyze returns.
 * Values are unsigned encoded luma, 0..255; this is not a linear-light or RGB measurement.
 * Change streamId when the camera, zoom/crop transform, rotation convention or source changes.
 */
data class LumaFrame(
    val timestampNs: Long,
    val width: Int,
    val height: Int,
    val buffer: ByteBuffer,
    val rowStride: Int,
    val pixelStride: Int = 1,
    val region: FrameRegion = FrameRegion(0, 0, width, height),
    val streamId: Long = 0,
    /** Optional same-frame color, in the same unrotated coordinate system as Y. */
    val color: RealtimeColorInput? = null,
    /** Caller confirms the selected source background should be white/gray. Not inferred. */
    val assumeNeutralBackground: Boolean = false,
)

/** Buffer position is the first component sample; caller owns all buffers until analyze returns. */
data class ColorPlane(val buffer: ByteBuffer, val rowStride: Int, val pixelStride: Int = 1)
enum class YuvColorMatrix { BT601, BT709, BT2020 }
enum class YuvColorRange { LIMITED, FULL }
sealed interface RealtimeColorInput

/** RGB order, 8 bits per component. pixelStride=4 also accepts RGBA with alpha ignored. */
data class RgbColorPlane(val plane: ColorPlane) : RealtimeColorInput

/** Packed opaque ARGB pixels, as supplied by Bitmap.getPixels; no retained ownership. */
data class ArgbColorPixels(val pixels: IntArray, val rowStridePixels: Int, val offsetPixels: Int = 0) : RealtimeColorInput

/** 8-bit YUV 4:2:0. Y comes from LumaFrame; U/V are ceil(width/2) x ceil(height/2). */
data class Yuv420ColorPlanes(
    val u: ColorPlane,
    val v: ColorPlane,
    val matrix: YuvColorMatrix,
    val range: YuvColorRange,
) : RealtimeColorInput

/** Initial engineering thresholds, not learned/calibrated probabilities or phone guarantees. */
data class RealtimeDetectionConfig(
    val axis: FrameStripeAxis = FrameStripeAxis.ROWS,
    val samplesPerRegion: Int = 32,
    val maxAxisLength: Int = 2160,
    val minPeriodPixels: Int = 4,
    val maxPeriodPixels: Int = 128,
    val minCycles: Int = 4,
    val minAmplitudeLuma: Double = 2.0,
    val minAutocorrelation: Double = .65,
    val minExplainedFraction: Double = .60,
    val minRegionSupport: Double = .75,
    val historySize: Int = 8,
    val minHistoryFrames: Int = 4,
    val minPhaseTravelCycles: Double = .08,
    val fullSearchInterval: Int = 8,
    val trackedSearchRadius: Int = 2,
    val maxFrameGapNs: Long = 250_000_000,
    val maxSceneDifference: Double = .10,
    val maxRelativeExposureChange: Double = .20,
    val minColorHistoryFrames: Int = 3,
    /** Camera integrations may run one full-preview rolling monitor alongside selected-ROI analysis. */
    val enableRollingLuma: Boolean = true,
) {
    init {
        require(samplesPerRegion in 8..256 && maxAxisLength in 64..8192)
        require(minPeriodPixels >= 4 && maxPeriodPixels in minPeriodPixels..1024)
        require(minCycles in 4..32)
        require(minAmplitudeLuma.isFinite() && minAmplitudeLuma > 0)
        require(minAutocorrelation in .5..1.0 && minExplainedFraction in .3..1.0)
        require(minRegionSupport in .5..1.0)
        require(historySize in 4..64 && minHistoryFrames in 3..historySize)
        require(minPhaseTravelCycles in .02..1.0)
        require(fullSearchInterval in 1..120 && trackedSearchRadius in 1..16)
        require(maxFrameGapNs in 1..5_000_000_000L)
        require(maxSceneDifference in .01..1.0 && maxRelativeExposureChange in .01..1.0)
        require(minColorHistoryFrames in 1..16)
    }
}

enum class RealtimeDetectionStatus {
    INSUFFICIENT_DATA, LOW_AMPLITUDE, NO_CLEAR_PERIODICITY, INCONSISTENT_REGIONS,
    /** Periodic spatial evidence, but no sufficient temporal variation yet. Not a clean verdict. */
    SPATIAL_CANDIDATE,
    /** Consistent periodic evidence plus recent phase variation; still not proof of LED flicker. */
    TEMPORAL_CANDIDATE,
    UNSTABLE_SCENE, STALE_FRAME,
    /** Color variation measured, but neutral-source confirmation or repeated evidence is missing. */
    SPATIAL_COLOR_PATTERN,
    SUSPECTED_BROAD_COLOR_BAND,
    /** Wide luminance modulation moving independently of registered scene content. */
    SUSPECTED_ROLLING_LUMA,
}

enum class RealtimeColorStatus {
    NO_COLOR_DATA, INSUFFICIENT_DATA, NO_CLEAR_COLOR_BANDING, STALE_FRAME,
    SPATIAL_COLOR_PATTERN, SUSPECTED_BROAD_COLOR_BAND,
}

/** Normalized chroma 255*(R-G)/(R+G+B) or 255*(B-G)/(R+G+B), NOT RGB gains.
 * binProfile is a 32-bin output snapshot; NaN denotes an unsupported bin. No period is invented.
 */
data class RealtimeColorBandEvidence(
    val axis: FrameStripeAxis,
    val channel: String,
    val chromaSpread: Double,
    val regionSupport: Double,
    val validBinFraction: Double,
    val binProfile: FloatArray,
)

data class RealtimeColorResult(
    val status: RealtimeColorStatus = RealtimeColorStatus.NO_COLOR_DATA,
    val bands: List<RealtimeColorBandEvidence> = emptyList(),
    val historyFrames: Int = 0,
    val neutralBackgroundConfirmed: Boolean = false,
) {
    val isSuspected: Boolean get() = status == RealtimeColorStatus.SUSPECTED_BROAD_COLOR_BAND
}

enum class RollingLumaStatus { INSUFFICIENT_DATA, WARMING_UP, NO_EVIDENCE, CONTENT_UNRESOLVED,
    SPATIAL_CANDIDATE, SUSPECTED_ROLLING_LUMA, STALE_FRAME }

/** Difference between registered frames, not an estimate of current correction gains.
 * observations are sampled at bounded cadence; timestampNs belongs to the last actual scan.
 * It takes several independent strips and sustained phase travel to promote a candidate.
 */
data class RollingLumaEvidence(
    val status: RollingLumaStatus = RollingLumaStatus.WARMING_UP,
    val timestampNs: Long? = null,
    val didScan: Boolean = false,
    val cyclesPerRegion: Double? = null,
    val differentialAmplitudeRelative: Double = 0.0,
    val explainedFraction: Double = 0.0,
    val supportingStrips: Int = 0,
    val textureCorrelation: Double = 0.0,
    val contentShiftBins: Double = 0.0,
    val historyScans: Int = 0,
    val phaseTravelCycles: Double = 0.0,
    val streamId: Long? = null,
    val region: FrameRegion? = null,
    val axis: FrameStripeAxis? = null,
) {
    val isSuspected: Boolean get() = status == RollingLumaStatus.SUSPECTED_ROLLING_LUMA
}

enum class TemporalStripeStatus { NO_TRACK, WARMING_UP, STATIONARY_OR_UNRESOLVED, PHASE_VARIATION }
enum class RealtimeSearchMode { NONE, FULL, TRACKED }
enum class RealtimeResetReason { START, MANUAL, GEOMETRY_OR_STREAM_CHANGED, FRAME_GAP, SCENE_OR_EXPOSURE_CHANGED, TRACK_LOST }

/**
 * Measurement, NOT correction gains. All distances are input-plane pixels inside region.
 * periodicLumaComponent[i] models A*cos(2*pi*i/periodPixels + phaseRadians), with its mean
 * removed. i=0 is region.top (ROWS) or region.left (COLUMNS). Positive is a bright candidate.
 * The component can include real texture; a repair module must independently validate it.
 * Arrays are output snapshots, never retained by the tracker. spatialScore is heuristic.
 */
data class RealtimeStripeMeasurement(
    val periodPixels: Double,
    val phaseRadians: Double,
    val amplitudeLuma: Double,
    val residualRmsLuma: Double,
    val autocorrelation: Double,
    val explainedFraction: Double,
    val regionSupport: Double,
    val spatialScore: Double,
    val periodicLumaComponent: FloatArray,
)

data class TemporalStripeEvidence(
    val status: TemporalStripeStatus,
    val historyFrames: Int,
    val phaseTravelCycles: Double,
    /** Coarse content-change diagnostic, not optical flow or a calibrated motion score. */
    val sceneDifference: Double,
    /** Recent steps exceeding minPhaseTravelCycles/(historySize-1); at least two are required. */
    val phaseChangingSteps: Int = 0,
)

data class RealtimeDetectionResult(
    val timestampNs: Long,
    val streamId: Long,
    val frameWidth: Int,
    val frameHeight: Int,
    val region: FrameRegion,
    val axis: FrameStripeAxis,
    val status: RealtimeDetectionStatus,
    val measurement: RealtimeStripeMeasurement?,
    val temporal: TemporalStripeEvidence,
    val searchMode: RealtimeSearchMode,
    val resetReason: RealtimeResetReason? = null,
    val color: RealtimeColorResult = RealtimeColorResult(),
    /** Original luminance decision remains available when the overall status reports color. */
    val luminanceStatus: RealtimeDetectionStatus = status,
    val rollingLuma: RollingLumaEvidence = RollingLumaEvidence(),
) {
    val isSuspected: Boolean get() = status == RealtimeDetectionStatus.TEMPORAL_CANDIDATE || color.isSuspected || rollingLuma.isSuspected
}
