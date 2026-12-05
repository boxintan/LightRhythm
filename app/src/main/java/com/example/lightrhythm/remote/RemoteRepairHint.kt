package com.example.lightrhythm.remote

import com.example.lightrhythm.model.BandingResult
import com.example.lightrhythm.model.BandingStatus

/**
 * A's detection conclusion, flattened into the neutral description the repair algorithm consumes.
 *
 * Only conclusions travel across this boundary. A's raw row sequences ([BandingResult.rowResidual]
 * in particular) carry scene content and are explicitly not a repair gain, so they are never
 * forwarded to the cloud model.
 *
 * Keeping the hint a plain data class — rather than passing [BandingResult] around — means the
 * cloud client stays provider-agnostic and a future on-device algorithm can consume the same
 * input without depending on A's package.
 */
internal data class RemoteRepairHint(
    val kind: Kind,
    val periodRows: Int?,
    val channels: List<String> = emptyList(),
) {
    enum class Kind {
        /** A found periodic brightness rows only. */
        LUMINANCE,

        /** A found periodic colour rows with no luminance variation. */
        COLOR,

        /** Both luminance and at least one colour channel are periodic. */
        MIXED,
    }

    /** One English sentence describing exactly what the detector measured. */
    val promptDescription: String
        get() = buildString {
            append(
                when (kind) {
                    Kind.LUMINANCE -> "periodic brightness banding"
                    Kind.COLOR -> "periodic colour banding with no brightness variation"
                    Kind.MIXED -> "periodic brightness and colour banding"
                }
            )
            if (channels.isNotEmpty()) {
                append(" in the ${channels.joinToString(" and ")} channels")
            }
            periodRows?.let { append(", one band every ~$it image rows") }
        }

    companion object {
        /**
         * Returns null when A reported nothing this module may repair; the caller must not
         * spend a cloud request in that case.
         */
        fun from(detection: BandingResult): RemoteRepairHint? {
            val colourChannels = detection.colorEvidence?.channels
                ?.filter { it.status == BandingStatus.SUSPECTED }
                .orEmpty()
            val luminance = detection.status == BandingStatus.SUSPECTED
            if (!luminance && colourChannels.isEmpty()) return null

            val period = detection.candidatePeriodRows
                ?: colourChannels.mapNotNull { it.candidatePeriodRows }.maxOrNull()

            return RemoteRepairHint(
                kind = when {
                    luminance && colourChannels.isNotEmpty() -> Kind.MIXED
                    luminance -> Kind.LUMINANCE
                    else -> Kind.COLOR
                },
                periodRows = period,
                channels = colourChannels.map { it.channel }.distinct(),
            )
        }
    }
}
