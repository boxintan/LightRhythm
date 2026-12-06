package com.example.lightrhythm.detection

import com.example.lightrhythm.model.*
import java.nio.ByteBuffer
import kotlin.math.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class MoireSpectrumTest {
    private fun wave(size: Int, kx: Double, ky: Double, phase: Double = .4): DoubleArray =
        DoubleArray(size*size) { 8*cos(2*PI*(kx*(it%size)+ky*(it/size))/size+phase) }.also {
            removeSpatialColorPlane(it,size)
        }
    @Test fun fractionalAndObliqueFrequenciesHaveDualRepresentationSupport() {
        for(size in listOf(16,32,64)) for(angle in listOf(.23,.61,1.14)) {
            val frequency=size/3.4
            val values=wave(size,frequency*cos(angle),frequency*sin(angle))
            val peak=analyzeMoireSpectrum(values,DoubleArray(values.size){values[it]*1.3},size)
            assertNotNull("size=$size angle=$angle",peak)
            assertTrue(peak!!.concentration>=.55)
            assertEquals(3.4,peak.periodPixels,.65)
        }
    }
    @Test fun channelSignAndPhaseDoNotDetermineDetection() {
        for(phase in listOf(.0,1.1,2.8)) for(sign in listOf(-1,1)) {
            val values=wave(32,7.3,3.7,phase).map {it*sign}.toDoubleArray()
            assertNotNull(analyzeMoireSpectrum(values,values.copyOf(),32))
        }
    }
    @Test fun independentNoiseIsNotConcentratedDualChroma() {
        val random=Random(4378)
        repeat(30) {
            val noise=DoubleArray(32*32){random.nextDouble(-12.0,12.0)}
            removeSpatialColorPlane(noise,32)
            assertNull(analyzeMoireSpectrum(noise,noise.copyOf(),32))
        }
    }
    @Test fun aSingleColorEdgeBroadWaveAndPixelCheckerboardAreRejected() {
        for(mode in 0..2) {
            val values=DoubleArray(32*32) {
                val x=it%32;val y=it/32
                when(mode) {0->if(x<17) -12.0 else 12.0;1->12*cos(2*PI*y/128);else->if((x+y)%2==0) -12.0 else 12.0}
            }.also {removeSpatialColorPlane(it,32)}
            assertNull("mode=$mode",analyzeMoireSpectrum(values,values.copyOf(),32))
        }
    }
    @Test fun denominatorOnlyPeriodicityAndDifferentSpectraCannotAgree() {
        val a=wave(32,7.2,3.1)
        assertNull(analyzeMoireSpectrum(a,DoubleArray(a.size),32))
        assertNull(analyzeMoireSpectrum(a,wave(32,3.2,8.1),32))
        val low=wave(32,0.0,2.65)
        assertNull(analyzeMoireSpectrum(low,low.copyOf(),32))
        val resolved=wave(32,0.0,3.4)
        assertNotNull(analyzeMoireSpectrum(resolved,resolved.copyOf(),32))
    }
    @Test fun spectralAnalysisLeavesItsInputUnchanged() {
        val a=wave(32,7.2,3.1);val b=a.map {it*2}.toDoubleArray()
        val aa=a.copyOf();val bb=b.copyOf()
        analyzeMoireSpectrum(a,b,32)
        assertArrayEquals(aa,a,0.0);assertArrayEquals(bb,b,0.0)
    }
    @Test fun weakFineFringesOnCurvedShadingNeedStrongSpectralAgreement() {
        val size=16
        val values=DoubleArray(size*size){i->
            val x=(i%size-7.5)/size;val y=(i/size-7.5)/size
            30*x*x+22*y*y+1.2*cos(2*PI*(i/size)/5.5)
        }.also {removeSpatialColorPlane(it,size)}
        val peak=analyzeMoireSpectrum(values,values.map {it*1.1}.toDoubleArray(),size)
        assertNotNull(peak);assertTrue(peak!!.weakSignal)
        assertTrue(peak.concentration>=.60)
        val perturbed=values.mapIndexed {i,v->v*1.1+.2*cos(4*PI*(i%size)/size)}.toDoubleArray()
        assertNotNull(analyzeMoireSpectrum(values,perturbed,size))
        val random=Random(8967)
        repeat(20) {
            val noise=DoubleArray(size*size){random.nextDouble(-1.4,1.4)}
            assertNull(analyzeMoireSpectrum(noise,noise.copyOf(),size))
        }
    }
    @Test fun localCueNeedsTwoIndependentCompatibleWeakSpectralWindows() {
        fun tile(x:Int,period:Double=5.0)=MoireTile(x,0,16,"R-G",0,3,period,.99,
            "dual-chroma-spectrum-weak",.72)
        assertFalse(MoireResult(listOf(tile(0)),16).isSuspected)
        assertFalse(MoireResult(listOf(tile(0),tile(8)),16).isSuspected)
        assertFalse(MoireResult(listOf(tile(0),tile(24,12.0)),16).isSuspected)
        val local=MoireResult(listOf(tile(0),tile(24,5.8)),16)
        assertTrue(local.isLocalSuspected);assertTrue(local.isSuspected)
        assertFalse(MoireResult(listOf(tile(0).copy(correlation=.5),tile(24)),16).isSuspected)
    }
    @Test fun liveMonitorDetectsFineCurvedChromaAcrossIndependentAreas() {
        val w=640;val h=360
        val pixels=IntArray(w*h) {
            val x=it%w;val y=it/w
            val v=(18*cos(2*PI*((x*cos(.41)+y*sin(.41))/3.4+x*x/80000.0))).roundToInt()
            (255 shl 24) or ((180+v) shl 16) or (180 shl 8) or (180-v)
        }
        val frame=LumaFrame(0,w,h,ByteBuffer.allocate(pixels.size),w,color=ArgbColorPixels(pixels,w))
        val monitor=RealtimeMoireMonitor()
        val results=(0 until 15).map {monitor.analyze(frame.copy(timestampNs=it*110_000_000L))}
        assertTrue(results.any {it.isSuspected})
        assertTrue(results.filter {it.isSuspected}.all {hasIndependentMoireSupport(it.observations.map {it.tile})})
    }
}
