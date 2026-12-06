package com.example.lightrhythm.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.example.lightrhythm.detection.*
import com.example.lightrhythm.model.ArgbColorPixels
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.*

class SharedPhotoMoireCameraTest {
    private val context get()=InstrumentationRegistry.getInstrumentation().targetContext
    @Test fun nativeSnapshotPreservesDetailOwnsPixelsAndMatchesPhotoVerdict() {
        val w=1024;val h=768
        val pixels=IntArray(w*h) {
            val x=it%w;val y=it/w;val v=(18*sin(2*PI*(y/15.0+x*x/18000.0))).roundToInt()
            (255 shl 24) or ((185+v) shl 16) or (185 shl 8) or (185-v)
        }
        val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888).apply {setPixels(pixels,0,w,0,0,w,h)}
        try {
            val expected=detectMoire(bitmap)
            val snapshot=nativeMoireSnapshot(bitmap,0,9)
            bitmap.eraseColor(0xffbbbbbb.toInt())
            assertEquals(w,snapshot.width);assertEquals(h,snapshot.height)
            assertArrayEquals(pixels,(snapshot.color as ArgbColorPixels).pixels)
            val result=RealtimeMoireMonitor().analyze(snapshot)
            assertEquals(expected,result.singleFrameResult)
        } finally {bitmap.recycle()}
    }

    @Test fun clearlyVisibleVideoFramesRemainDetectableWhenTheAngleIsFrozen() {
        val path=InstrumentationRegistry.getArguments().getString("moireReplayDirectory")
        assumeTrue("No private moire replay requested",path!=null)
        val input=File(requireNotNull(path)).canonicalFile
        val rows=File(input,"frames.tsv").readLines().drop(1).associate {line->
            val f=line.split('\t');f[0].toInt() to f[2]
        }
        // Visually selected clear fringes; disappearing/occluded frames are not positive labels.
        for(index in listOf(0,160,280)) {
            val bitmap=requireNotNull(BitmapFactory.decodeFile(File(input,requireNotNull(rows[index])).path))
            try {
                val expected=detectMoire(bitmap)
                assertTrue("Visible fixed frame $index missed by photo kernel",expected.isSuspected)
                val monitor=RealtimeMoireMonitor()
                val snapshot=nativeMoireSnapshot(bitmap,0,index.toLong())
                val first=monitor.analyze(snapshot)
                assertEquals(expected,first.singleFrameResult)
                val repeated=monitor.analyze(snapshot.copy(timestampNs=250_000_000))
                assertTrue("Visible frame $index missed while frozen",repeated.isSuspected)
            } finally {bitmap.recycle()}
        }
    }

    @Test(timeout=10_000) fun busyAnalysisNeverBlocksPreviewOrQueuesAnotherSnapshot() {
        val entered=CountDownLatch(1);val release=CountDownLatch(1)
        val worker=AsyncMoireMonitor(analyze={frame->
            entered.countDown();check(release.await(5,TimeUnit.SECONDS))
            assertEquals(0xff123456.toInt(),(frame.color as ArgbColorPixels).pixels[0])
            RealtimeMoireResult(frame.timestampNs,frame.streamId,frame.region,RealtimeMoireStatus.NO_CLEAR_MOIRE,
                emptyList(),52,52,true,frame.timestampNs)
        })
        val source=Bitmap.createBitmap(320,280,Bitmap.Config.ARGB_8888).apply {eraseColor(0xff123456.toInt())}
        try {
            worker.reset(7)
            assertTrue(worker.submit(0,7){nativeMoireSnapshot(source,0,7)})
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            source.eraseColor(0xff000000.toInt())
            assertFalse(worker.submit(250_000_000,7){error("Busy frame was copied")})
            release.countDown()
            val deadline=SystemClock.elapsedRealtime()+5_000
            while(worker.latest(250_000_000,7)==null && SystemClock.elapsedRealtime()<deadline) Thread.sleep(5)
            assertNotNull(worker.latest(250_000_000,7))
        } finally {release.countDown();worker.close();source.recycle()}
    }

    @Test fun privateVideoRawFrameMatchesPhotoAlgorithmAndRecordsConfirmation() {
        val path=InstrumentationRegistry.getArguments().getString("moireReplayDirectory")
        assumeTrue("No private moire replay requested",path!=null)
        val input=File(requireNotNull(path)).canonicalFile
        val lines=File(input,"frames.tsv").readLines();require(lines.first()=="index\ttimestampNs\tfile")
        val worker=AsyncMoireMonitor();worker.reset(77)
        val output=File(context.getExternalFilesDir(null),"shared-photo-moire-${System.currentTimeMillis()}.csv")
        var last=Long.MIN_VALUE;var scans=0;var positive=0;var confirmed=0;var first:Long?=null
        try {
            output.bufferedWriter().use {report->
                report.appendLine("index,timestampNs,photoPositive,realtimePositive,heldAfterMiss,status,snapshotMs,completionMs,tiles")
                for(line in lines.drop(1)) {
                    val f=line.split('\t');val timestamp=f[1].toLong()
                    if(last!=Long.MIN_VALUE && timestamp-last<200_000_000) continue
                    val file=File(input,f[2]).canonicalFile;require(file.toPath().startsWith(input.toPath()))
                    val bitmap=requireNotNull(BitmapFactory.decodeFile(file.path))
                    try {
                        val expected=detectMoire(bitmap)
                        val start=System.nanoTime()
                        assertTrue(worker.submit(timestamp,77){nativeMoireSnapshot(bitmap,timestamp,77)})
                        val submitted=System.nanoTime()
                        val deadline=SystemClock.elapsedRealtime()+10_000
                        var result=worker.latest(timestamp,77)
                        while(result?.timestampNs!=timestamp && SystemClock.elapsedRealtime()<deadline) {
                            Thread.sleep(5);result=worker.latest(timestamp,77)
                        }
                        assertNotNull("Background analysis did not finish",result)
                        val r=requireNotNull(result);assertEquals(timestamp,r.timestampNs)
                        if(r.singleFrameResult!=null) assertEquals(expected,r.singleFrameResult)
                        else assertEquals(RealtimeMoireStatus.SCENE_CHANGED,r.status)
                        if(expected.isSuspected) positive++
                        if(r.isSuspected){confirmed++;if(first==null)first=timestamp}
                        scans++;last=timestamp
                        report.appendLine("${f[0]},$timestamp,${expected.isSuspected},${r.isSuspected},${r.heldAfterMiss},${r.status},${(submitted-start)/1e6},${(System.nanoTime()-start)/1e6},${expected.tiles.size}")
                    } finally {bitmap.recycle()}
                }
            }
        } finally {worker.close()}
        assertTrue("Positive video never reached a photo verdict",positive>0)
        assertTrue("Photo positives never reached the live hint",confirmed>0)
        android.util.Log.i("SharedMoireReplay","scans=$scans photoPositive=$positive confirmed=$confirmed firstNs=$first report=$output")
    }
}
