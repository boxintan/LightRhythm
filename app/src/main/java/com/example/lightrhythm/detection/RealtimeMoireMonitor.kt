package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import kotlin.math.abs

data class RealtimeMoireConfig(
    val minScanIntervalNs: Long = 200_000_000,
    val maxEvidenceAgeNs: Long = 2_000_000_000,
    val maxFrameGapNs: Long = 1_500_000_000,
    val minPositiveScans: Int = 2,
    val maxSceneDifference: Double = .12,
) {
    init {
        require(minScanIntervalNs in 1..1_000_000_000L)
        require(maxEvidenceAgeNs in minScanIntervalNs..5_000_000_000L)
        require(maxFrameGapNs in 1..maxEvidenceAgeNs)
        require(minPositiveScans in 1..8 && maxSceneDifference in .02..1.0)
    }
}

enum class RealtimeMoireStatus {
    NO_COLOR_DATA, INSUFFICIENT_DATA, STALE_FRAME, SCENE_CHANGED,
    SCANNING, SPATIAL_CANDIDATE, NO_CLEAR_MOIRE, SUSPECTED_MOIRE,
}

data class TimedMoireTile(val tile: MoireTile, val timestampNs: Long)

/** Observations come from ONE analyzed original frame. Spatial votes are never pooled
 * across frames. Confirmation only debounces recent complete photo-detector verdicts.
 */
data class RealtimeMoireResult(
    val timestampNs: Long,
    val streamId: Long,
    val region: FrameRegion,
    val status: RealtimeMoireStatus,
    val observations: List<TimedMoireTile>,
    val testedCells: Int,
    val totalCells: Int,
    val didScan: Boolean,
    val latestObservationTimestampNs: Long?,
    val resetReason: RealtimeResetReason? = null,
    val algorithmVersion: String = "shared-photo-moire-v2",
    val singleFrameResult: MoireResult? = null,
    val heldAfterMiss: Boolean = false,
    val confirmationCount: Int = 0,
) {
    val isSuspected: Boolean get() = status == RealtimeMoireStatus.SUSPECTED_MOIRE
}

/** Same single-frame entry as detectMoire(Bitmap). The camera runs this on a separate
 * bounded worker. This serial core never retains borrowed buffers after analyze returns.
 */
class RealtimeMoireMonitor(val config: RealtimeMoireConfig = RealtimeMoireConfig()) {
    private data class Geometry(val width: Int, val height: Int, val roi: FrameRegion, val stream: Long, val color: String)
    private var geometry: Geometry? = null
    private var lastFrameTimestamp: Long? = null
    private var lastSignature: DoubleArray? = null
    private var lastScanTimestamp: Long? = null
    private val decisions=ArrayDeque<Boolean>()
    private var confirmed=false
    private var negativeScans=0
    private var lastPositive: Pair<Long,MoireResult>?=null
    private var lastResult: RealtimeMoireResult? = null
    private var pendingReset: RealtimeResetReason? = RealtimeResetReason.START

    fun reset() {
        geometry=null;lastFrameTimestamp=null;lastSignature=null;lastScanTimestamp=null
        clearHistory();pendingReset=RealtimeResetReason.MANUAL
    }

    fun analyze(frame: LumaFrame): RealtimeMoireResult {
        validateRealtimeFrame(frame)
        val colorKey=when(val color=frame.color) {
            is Yuv420ColorPlanes -> "${color.matrix}/${color.range}"
            is ArgbColorPixels -> "ARGB"
            is RgbColorPlane -> "RGB"
            null -> "none"
        }
        val key=Geometry(frame.width,frame.height,frame.region,frame.streamId,colorKey)
        var reason=pendingReset
        if(geometry!=null && geometry!=key) {
            clearHistory();lastFrameTimestamp=null;lastSignature=null
            reason=RealtimeResetReason.GEOMETRY_OR_STREAM_CHANGED
        }
        val previous=lastFrameTimestamp
        if(previous!=null && frame.timestampNs<=previous) return empty(frame,RealtimeMoireStatus.STALE_FRAME)
        if(previous!=null && frame.timestampNs-previous>config.maxFrameGapNs) {
            clearHistory();lastSignature=null;reason=RealtimeResetReason.FRAME_GAP
        }
        geometry=key;lastFrameTimestamp=frame.timestampNs;pendingReset=null
        val reader=realtimeColorReader(frame)
        if(reader==null || frame.region.width<256 || frame.region.height<256) {
            clearHistory();lastSignature=null
            return empty(frame,if(reader==null) RealtimeMoireStatus.NO_COLOR_DATA else RealtimeMoireStatus.INSUFFICIENT_DATA,reason)
        }
        val roi=frame.region
        val signature=DoubleArray(192)
        for(y in 0..7) for(x in 0..7) {
            val p=reader(roi.left+((x+.5)*roi.width/8).toInt(),roi.top+((y+.5)*roi.height/8).toInt())
            val at=(y*8+x)*3
            signature[at]=(p ushr 16 and 255)/255.0
            signature[at+1]=(p ushr 8 and 255)/255.0
            signature[at+2]=(p and 255)/255.0
        }
        val change=lastSignature?.let {old->signature.indices.sumOf {abs(old[it]-signature[it])}/signature.size} ?: 0.0
        lastSignature=signature
        if(change>config.maxSceneDifference) {
            clearHistory()
            return empty(frame,RealtimeMoireStatus.SCENE_CHANGED,RealtimeResetReason.SCENE_OR_EXPOSURE_CHANGED)
        }
        val oldScan=lastScanTimestamp
        if(oldScan!=null && frame.timestampNs-oldScan<config.minScanIntervalNs) {
            val old=lastResult
            if(old!=null && frame.timestampNs-oldScan<=config.maxEvidenceAgeNs)
                return old.copy(timestampNs=frame.timestampNs,didScan=false,resetReason=reason)
        }
        // Exact photo selection of positions/scales, pixel validity and single-frame rules.
        val photo=analyzeMoireTiles(roi.width,roi.height) {left,top,width,height,out->
            for(y in 0 until height) for(x in 0 until width) out[y*width+x]=reader(roi.left+left+x,roi.top+top+y)
        }.let {r->r.copy(tiles=r.tiles.map {it.copy(x=it.x+roi.left,y=it.y+roi.top)})}
        decisions.addLast(photo.isSuspected)
        while(decisions.size>maxOf(3,config.minPositiveScans+1)) decisions.removeFirst()
        negativeScans=if(photo.isSuspected) 0 else negativeScans+1
        if(photo.isSuspected) lastPositive=frame.timestampNs to photo
        val count=decisions.count {it}
        if(!confirmed && count>=config.minPositiveScans) confirmed=true
        val lastPositiveAt=lastPositive?.first
        if(negativeScans>=2 || lastPositiveAt==null ||
            frame.timestampNs-lastPositiveAt>minOf(config.maxEvidenceAgeNs,750_000_000)) confirmed=false
        val held=confirmed && !photo.isSuspected
        val observed=if(held) lastPositive!! else frame.timestampNs to photo
        val status=when {
            confirmed -> RealtimeMoireStatus.SUSPECTED_MOIRE
            photo.tiles.isNotEmpty() -> RealtimeMoireStatus.SPATIAL_CANDIDATE
            else -> RealtimeMoireStatus.NO_CLEAR_MOIRE
        }
        val result=RealtimeMoireResult(frame.timestampNs,frame.streamId,roi,status,
            observed.second.tiles.map {TimedMoireTile(it,observed.first)},photo.testedTiles,116,true,frame.timestampNs,
            reason,singleFrameResult=photo,heldAfterMiss=held,confirmationCount=count)
        lastScanTimestamp=frame.timestampNs;lastResult=result
        return result
    }

    private fun clearHistory() {decisions.clear();confirmed=false;negativeScans=0;lastPositive=null;lastResult=null;lastScanTimestamp=null}
    private fun empty(frame: LumaFrame,status: RealtimeMoireStatus,reason: RealtimeResetReason?=null)=
        RealtimeMoireResult(frame.timestampNs,frame.streamId,frame.region,status,emptyList(),0,116,false,null,reason)
}
