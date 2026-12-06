package com.example.lightrhythm.detection

import kotlin.math.*

internal data class MoireSpectralPeak(val kx: Int, val ky: Int, val periodPixels: Double,
    val concentration: Double, val representationCorrelation: Double)

/** Local, fully valid color windows only. Complements integer-lag recurrence for fine,
 * tilted or gently curved fringes. A DC/edge gradient and independent noise are insufficient.
 * Both normalized and absolute chroma must concentrate at the SAME non-DC frequency.
 */
internal fun analyzeMoireSpectrum(normalized: DoubleArray, absolute: DoubleArray, size: Int): MoireSpectralPeak? {
    require(size in listOf(16,32,64,128) && normalized.size == size*size && absolute.size == size*size)
    require(normalized.all { it.isFinite() } && absolute.all { it.isFinite() })
    val window = DoubleArray(size) { .5 - .5 * cos(2 * PI * it / (size - 1)) }
    var ab = 0.0; var aa = 0.0; var bb = 0.0
    for (y in 0 until size) for (x in 0 until size) {
        val at = y * size + x; val w = window[y] * window[x]
        val a = normalized[at] * w; val b = absolute[at] * w
        ab += a*b; aa += a*a; bb += b*b
    }
    val cross = if (aa*bb > 1e-12) ab/sqrt(aa*bb) else 0.0
    if (cross < .9) return null
    fun powers(values: DoubleArray): DoubleArray {
        val re = DoubleArray(size*size) { values[it] * window[it/size] * window[it%size] }
        val im = DoubleArray(re.size)
        for (y in 0 until size) fftMoireLine(re,im,y*size,1,size)
        for (x in 0 until size) fftMoireLine(re,im,x,size,size)
        return DoubleArray(re.size) { re[it]*re[it]+im[it]*im[it] }
    }
    val a = powers(normalized); val b = powers(absolute)
    val totalA = a.sum(); val totalB = b.sum()
    if (totalA <= 1e-9 || totalB <= 1e-9) return null
    fun signed(i: Int) = if (i <= size/2) i else i-size
    var px = 0; var py = 0; var peak = 0.0
    for (y in 0 until size) for (x in 0 until size) {
        val kx = signed(x); val ky = signed(y)
        if (ky < 0 || (ky == 0 && kx <= 0)) continue
        val p = a[y*size+x]
        if (p > peak) { peak=p; px=x; py=y }
    }
    if (peak == 0.0) return null
    val dominantFrequency=hypot(signed(px).toDouble(),signed(py).toDouble())
    // Test the GLOBAL dominant frequency, not a sidelobe selected after band masking.
    // Otherwise a low-frequency edge/fundamental can lend its energy to an allowed neighbor.
    if(dominantFrequency<4 || dominantFrequency>size*.4) return null
    fun inNeighborhood(x: Int,y: Int,cx: Int,cy: Int): Boolean {
        val dx=abs(x-cx); val dy=abs(y-cy)
        return minOf(dx,size-dx)<=1 && minOf(dy,size-dy)<=1
    }
    val mx=(size-px)%size; val my=(size-py)%size
    var energyA=0.0; var energyB=0.0
    for(y in 0 until size) for(x in 0 until size) {
        if(inNeighborhood(x,y,px,py) || inNeighborhood(x,y,mx,my)) {
            energyA+=a[y*size+x];energyB+=b[y*size+x]
        }
    }
    val concentration=minOf(energyA/totalA,energyB/totalB)
    if(concentration < .55) return null
    val kx=signed(px);val ky=signed(py)
    return MoireSpectralPeak(kx,ky,size/hypot(kx.toDouble(),ky.toDouble()),concentration,cross)
}

private fun fftMoireLine(re: DoubleArray,im: DoubleArray,start: Int,stride: Int,n: Int) {
    var j=0
    for(i in 1 until n) {
        var bit=n shr 1
        while(j and bit != 0) {j=j xor bit;bit=bit shr 1}
        j=j xor bit
        if(i<j) {
            val a=start+i*stride;val b=start+j*stride
            var t=re[a];re[a]=re[b];re[b]=t
            t=im[a];im[a]=im[b];im[b]=t
        }
    }
    var length=2
    while(length<=n) {
        val wr=cos(-2*PI/length);val wi=sin(-2*PI/length)
        for(base in 0 until n step length) {
            var ur=1.0;var ui=0.0
            for(k in 0 until length/2) {
                val a=start+(base+k)*stride;val b=start+(base+k+length/2)*stride
                val vr=re[b]*ur-im[b]*ui;val vi=re[b]*ui+im[b]*ur
                re[b]=re[a]-vr;im[b]=im[a]-vi;re[a]+=vr;im[a]+=vi
                val nr=ur*wr-ui*wi;ui=ur*wi+ui*wr;ur=nr
            }
        }
        length=length shl 1
    }
}
