package com.example.lightrhythm.detection

import kotlin.math.*

internal data class MoireSpectralPeak(val kx: Int, val ky: Int, val periodPixels: Double,
    val concentration: Double, val representationCorrelation: Double, val weakSignal: Boolean = false)

/** Local, fully valid color windows only. Complements integer-lag recurrence for fine,
 * tilted or gently curved fringes. A DC/edge gradient and independent noise are insufficient.
 * Both normalized and absolute chroma must concentrate at the SAME non-DC frequency.
 */
internal fun analyzeMoireSpectrum(normalized: DoubleArray, absolute: DoubleArray, size: Int,
    luminance: DoubleArray? = null): MoireSpectralPeak? {
    require(size in listOf(16,32,64,128) && normalized.size == size*size && absolute.size == size*size)
    require(normalized.all { it.isFinite() } && absolute.all { it.isFinite() })
    fun rms(values: DoubleArray)=sqrt(values.sumOf {it*it}/values.size)
    if(minOf(rms(normalized),rms(absolute))>=1.5 &&
        (luminance==null || rms(normalized)>=rms(luminance)*.25)) {
        val strong=spectralPeak(normalized,absolute,size,.55,.9)
        if(strong!=null) return strong
    }
    // A weak fringe can sit on smooth curved screen shading. Remove only the orthogonal
    // quadratic background, then demand stronger dual-spectrum concentration/agreement.
    val a=normalized.copyOf();val b=absolute.copyOf()
    removeQuadraticBackground(a,size);removeQuadraticBackground(b,size)
    val amplitude=rms(a);val rawAmplitude=rms(b)
    if(minOf(amplitude,rawAmplitude)<.35 || maxOf(amplitude,rawAmplitude)>1.5) return null
    if(luminance!=null) {
        val light=luminance.copyOf();removeQuadraticBackground(light,size)
        if(amplitude<rms(light)*.25) return null
    }
    return spectralPeak(a,b,size,.60,.95)?.copy(weakSignal=true)
}

private fun removeQuadraticBackground(values: DoubleArray,size: Int) {
    val coordinates=DoubleArray(size){(it-(size-1)/2.0)/size}
    val meanSquare=coordinates.sumOf {it*it}/size
    val q=DoubleArray(size){coordinates[it]*coordinates[it]-meanSquare}
    var xx=0.0;var yy=0.0;var xy=0.0;var ex=0.0;var ey=0.0;var ec=0.0
    for(y in 0 until size) for(x in 0 until size) {
        val v=values[y*size+x];val cross=coordinates[x]*coordinates[y]
        xx+=v*q[x];yy+=v*q[y];xy+=v*cross
        ex+=q[x]*q[x];ey+=q[y]*q[y];ec+=cross*cross
    }
    for(y in 0 until size) for(x in 0 until size)
        values[y*size+x]-=xx/ex*q[x]+yy/ey*q[y]+xy/ec*coordinates[x]*coordinates[y]
}

private fun spectralPeak(normalized: DoubleArray,absolute: DoubleArray,size: Int,
    minimumConcentration: Double,minimumAgreement: Double): MoireSpectralPeak? {
    val window = DoubleArray(size) { .5 - .5 * cos(2 * PI * it / (size - 1)) }
    var ab = 0.0; var aa = 0.0; var bb = 0.0
    for (y in 0 until size) for (x in 0 until size) {
        val at = y * size + x; val w = window[y] * window[x]
        val a = normalized[at] * w; val b = absolute[at] * w
        ab += a*b; aa += a*a; bb += b*b
    }
    val cross = if (aa*bb > 1e-12) ab/sqrt(aa*bb) else 0.0
    if (cross < minimumAgreement) return null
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
    fun offset(before: Double,center: Double,after: Double): Double {
        val a=ln(maxOf(before,1e-30));val b=ln(maxOf(center,1e-30));val c=ln(maxOf(after,1e-30))
        val denominator=a-2*b+c
        return if(denominator< -1e-9) (.5*(a-c)/denominator).coerceIn(-.5,.5) else 0.0
    }
    val fx=signed(px)+offset(a[py*size+(px+size-1)%size],peak,a[py*size+(px+1)%size])
    val fy=signed(py)+offset(a[((py+size-1)%size)*size+px],peak,a[((py+1)%size)*size+px])
    val dominantFrequency=hypot(fx,fy)
    // Test the GLOBAL dominant frequency, not a sidelobe selected after band masking.
    // Otherwise a low-frequency edge/fundamental can lend its energy to an allowed neighbor.
    // Three actual cycles, estimated between DFT bins rather than rounding a 2.7-cycle
    // gradient up to three or rounding a valid 3.4-cycle texture down/out of band.
    // The finest 16px window resolves fine 2.5–6.4px fringes; do not require a fourth
    // rounded frequency bin and discard a genuine short-window peak. Larger windows
    // still require three cycles, so coarse isolated colored bands cannot use this rule.
    val minimumCycles=if(size==16) 2.5 else 3.0
    if(dominantFrequency<minimumCycles || dominantFrequency>size*.4) return null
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
    if(concentration < minimumConcentration) return null
    val kx=signed(px);val ky=signed(py)
    return MoireSpectralPeak(kx,ky,size/dominantFrequency,concentration,cross)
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
