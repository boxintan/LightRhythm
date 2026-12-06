package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import java.nio.ByteBuffer
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class RealtimeMoireMonitorTest {
    private fun rgb(r:Int,g:Int,b:Int)=(255 shl 24) or (r.coerceIn(0,255) shl 16) or
        (g.coerceIn(0,255) shl 8) or b.coerceIn(0,255)
    private fun frame(index:Int,width:Int=384,height:Int=384,pixel:(Int,Int)->Int={x,y->
        val v=(18*sin(2*PI*(y/15.0+x*x/18000.0))).roundToInt();rgb(185+v,185,185-v)
    }):LumaFrame {
        val pixels=IntArray(width*height){pixel(it%width,it/width)}
        return LumaFrame(index*250_000_000L,width,height,ByteBuffer.allocate(pixels.size),width,
            color=ArgbColorPixels(pixels,width))
    }
    @Test fun analyzedFramesUseExactlyThePhotoPositionsScalesAndPredicates() {
        for(mode in 0..2) {
            val f=if(mode==0) frame(0) else frame(0){x,y->if(mode==1)rgb(180,180,180) else rgb(120+x/5,150+y/6,170)}
            val reader=realtimeColorReader(f)!!
            val photo=analyzeMoireTiles(f.width,f.height){left,top,w,h,out->
                for(y in 0 until h)for(x in 0 until w)out[y*w+x]=reader(left+x,top+y)
            }
            val live=RealtimeMoireMonitor().analyze(f)
            assertTrue(live.didScan);assertEquals(photo,live.singleFrameResult)
            assertEquals(photo.tiles,live.observations.map {it.tile})
            assertEquals(photo.testedTiles,live.testedCells)
        }
    }
    @Test fun frozenMoireNeedsNoMovementAndIsDebouncedAcrossWholeFrameVerdicts() {
        val monitor=RealtimeMoireMonitor();val f=frame(0)
        val first=monitor.analyze(f)
        assertTrue(first.singleFrameResult!!.isSuspected);assertFalse(first.isSuspected)
        val second=monitor.analyze(f.copy(timestampNs=250_000_000))
        assertTrue(second.isSuspected)
        assertTrue(second.observations.all {it.timestampNs==second.timestampNs})
    }
    @Test fun fullNegativePhotoScanCanImmediatelyReportNoClearEvidence() {
        val r=RealtimeMoireMonitor().analyze(frame(0){_,_->rgb(185,185,185)})
        assertEquals(RealtimeMoireStatus.NO_CLEAR_MOIRE,r.status)
        assertEquals(52,r.testedCells);assertTrue(r.didScan)
    }
    @Test fun skippedFramesKeepActualObservationTimeAndDoNotPretendToBeNewScans() {
        val m=RealtimeMoireMonitor();val f=frame(0)
        val first=m.analyze(f);val skipped=m.analyze(f.copy(timestampNs=30_000_000))
        assertFalse(skipped.didScan);assertEquals(30_000_000L,skipped.timestampNs)
        assertEquals(first.latestObservationTimestampNs,skipped.latestObservationTimestampNs)
        assertEquals(first.singleFrameResult,skipped.singleFrameResult)
        assertFalse(skipped.isSuspected)
    }
    @Test fun onlyRealPositiveScansCountTowardsConfirmation() {
        val m=RealtimeMoireMonitor();val f=frame(0)
        m.analyze(f)
        repeat(5){assertFalse(m.analyze(f.copy(timestampNs=(it+1)*30_000_000L)).isSuspected)}
        val clean=frame(1){_,_->rgb(185,185,185)}
        assertFalse(m.analyze(clean).isSuspected)
        assertTrue(m.analyze(f.copy(timestampNs=500_000_000)).isSuspected)
    }
    @Test fun aSingleMissMayHoldButTwoCleanScansClearOldEvidence() {
        val m=RealtimeMoireMonitor();val f=frame(0)
        m.analyze(f);assertTrue(m.analyze(f.copy(timestampNs=250_000_000)).isSuspected)
        val result=m.analyze(frame(2){_,_->rgb(185,185,185)})
        assertTrue(result.isSuspected);assertTrue(result.heldAfterMiss)
        assertTrue(result.observations.all {it.timestampNs==250_000_000L})
        val cleared=m.analyze(frame(3){_,_->rgb(185,185,185)})
        assertFalse(cleared.isSuspected);assertTrue(cleared.observations.isEmpty())
    }
    @Test fun missingColorSmallFramesAndOutOfOrderInputAreUnassessed() {
        val m=RealtimeMoireMonitor()
        assertEquals(RealtimeMoireStatus.NO_COLOR_DATA,m.analyze(frame(0).copy(color=null)).status)
        assertEquals(RealtimeMoireStatus.INSUFFICIENT_DATA,m.analyze(frame(1,128,128)).status)
        val f=frame(2);m.analyze(f)
        assertEquals(RealtimeMoireStatus.STALE_FRAME,m.analyze(f).status)
    }
    @Test fun invalidInputIsRejectedBeforeChangingHistory() {
        val a=RealtimeMoireMonitor();val b=RealtimeMoireMonitor();val f=frame(0)
        a.analyze(f);b.analyze(f)
        assertThrows(IllegalArgumentException::class.java){a.analyze(f.copy(timestampNs=250_000_000,
            color=ArgbColorPixels(IntArray(2),f.width)))}
        assertEquals(b.analyze(f.copy(timestampNs=250_000_000)),a.analyze(f.copy(timestampNs=250_000_000)))
    }
    @Test fun gapStreamRoiAndManualResetClearTemporalConfirmation() {
        for(mode in 0..3) {
            val m=RealtimeMoireMonitor();val f=frame(0)
            m.analyze(f);m.analyze(f.copy(timestampNs=250_000_000))
            val next=when(mode){
                0->f.copy(timestampNs=2_000_000_000)
                1->f.copy(timestampNs=0,streamId=1)
                2->f.copy(timestampNs=500_000_000,region=FrameRegion(20,20,360,360))
                else->{m.reset();f}
            }
            val r=m.analyze(next)
            assertFalse(r.isSuspected);assertNotNull(r.resetReason)
        }
    }
    @Test fun sceneCutImmediatelyInvalidatesThePreviousVerdict() {
        val m=RealtimeMoireMonitor();val f=frame(0)
        m.analyze(f);m.analyze(f.copy(timestampNs=250_000_000))
        val r=m.analyze(frame(2){_,_->rgb(50,50,50)})
        assertEquals(RealtimeMoireStatus.SCENE_CHANGED,r.status)
        assertFalse(r.isSuspected);assertTrue(r.observations.isEmpty())
    }
    @Test fun roiCoordinatesAndBorrowedInputOwnershipArePreserved() {
        val m=RealtimeMoireMonitor();val f=frame(0).copy(region=FrameRegion(30,40,350,360))
        val pixels=(f.color as ArgbColorPixels).pixels;val before=pixels.copyOf()
        val r=m.analyze(f)
        assertArrayEquals(before,pixels);assertEquals(0,f.buffer.position())
        assertTrue(r.observations.all {it.tile.x>=30 && it.tile.y>=40 && it.tile.x+it.tile.size<=350 && it.tile.y+it.tile.size<=360})
    }
    @Test fun timestampOriginDoesNotChangeClassificationOrScanCadence() {
        fun run(origin:Long):List<Pair<RealtimeMoireStatus,Boolean>> {
            val m=RealtimeMoireMonitor();val f=frame(0)
            return (0 until 20).map {val r=m.analyze(f.copy(timestampNs=origin+it*33_333_333L));r.status to r.didScan}
        }
        assertEquals(run(0),run(4_000_000_000_000))
    }
    @Test fun brightGradientsTintedGrayTextureBroadBandsAndNoiseStayNegative() {
        val random=Random(9551)
        for(mode in 0..3) {
            val m=RealtimeMoireMonitor()
            val f=frame(0){x,y->when(mode){
                0->rgb(140+x/8,150+y/8,170)
                1->{val v=(140+60*sin(2*PI*y/17)).roundToInt();rgb(v+42,v+14,v)}
                2->{val v=(20*sin(2*PI*y/512)).roundToInt();rgb(185+v,185,185-v)}
                else->rgb(180+random.nextInt(-20,21),180,180+random.nextInt(-20,21))
            }}
            assertFalse(m.analyze(f).isSuspected)
            assertFalse(m.analyze(f.copy(timestampNs=250_000_000)).isSuspected)
        }
    }
}
