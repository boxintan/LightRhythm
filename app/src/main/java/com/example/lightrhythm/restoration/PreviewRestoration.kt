package com.example.lightrhythm.restoration

/** Camera-sized correction maps. Spatial analysis is shared with the still-photo renderer. */
internal class PreviewRestoration(
    val width: Int,
    val height: Int,
    val colorMap: FloatArray,
    val detailMap: FloatArray?,
    val threshold: Float,
    val moire: Boolean,
    val modes: List<RestorationMode>,
    val hasRegion: Boolean,
    val bandDecision: BandDecision? = null,
    val vivid: Boolean = false,
) {
    val label: String get() = modes.joinToString("、") { it.title }

    companion object {
        const val ANALYSIS_LIMIT = 256

        fun estimate(
            pixels: IntArray, width: Int, height: Int,
            region: ((Float, Float) -> Float)?, allowLuma: Boolean, moireEvidence: Boolean,
            useBandModel: Boolean = false,
        ): PreviewRestoration? {
            if (minOf(width, height) < 48) return null
            val plan = analyzeRestoration(
                pixels, width, height, RestorationMode.AUTO, region, allowLuma, moireEvidence,
                ANALYSIS_LIMIT, lumaAcrossColumns = false, colorAcrossColumns = true,
                collectBandFeatures = useBandModel,
            ) ?: return null
            val decision = plan.color?.takeIf { useBandModel && plan.moire == null }?.let {
                BandPolicy.predict(it.features, it.columns)
            }
            return pack(plan, region != null, decision)
        }

        internal fun pack(
            plan: RestorationPlan, hasRegion: Boolean, decision: BandDecision?, vivid: Boolean = false,
        ): PreviewRestoration {
            val (image, color, luma, moire, modes, colorWeight) = plan
            val mask = moire?.surface ?: colorWeight
            val blue = moire?.blue ?: color?.blue
            val red = moire?.red ?: color?.red
            val colorLuma = color?.luma?.takeIf { luma == null }
            val colorColumns = color?.columns == true
            // Each group is a bilinearly sampled RGBA texture, in Rec.601 sample units.
            val colorMap = FloatArray(image.y.size * 4)
            val detailMap = if (luma != null || moire != null) FloatArray(colorMap.size) else null
            for (row in 0 until image.height) for (column in 0 until image.width) {
                val pixel = row * image.width + column
                val target = pixel * 4
                colorMap[target] = blue?.get(pixel) ?: 0f
                colorMap[target + 1] = red?.get(pixel) ?: 0f
                colorMap[target + 2] = mask?.get(pixel) ?: 0f
                colorMap[target + 3] = if (moire != null) image.y[pixel]
                    else colorLuma?.get(if (colorColumns) column else row) ?: 0f
                if (detailMap != null) {
                    detailMap[target] = luma?.gains?.get(if (luma.columns) column else row) ?: 1f
                    detailMap[target + 1] = moire?.luma?.get(pixel) ?: 0f
                    detailMap[target + 2] = moire?.weight?.get(pixel) ?: 0f
                    detailMap[target + 3] = moire?.flatLuma?.get(pixel) ?: 0f
                }
            }
            return PreviewRestoration(image.width, image.height, colorMap, detailMap,
                image.surfaceThreshold, moire != null, modes, hasRegion, decision, vivid)
        }
    }
}
