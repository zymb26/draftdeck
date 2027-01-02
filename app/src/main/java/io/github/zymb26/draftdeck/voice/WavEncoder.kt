package io.github.zymb26.draftdeck.voice

import kotlin.math.sqrt

data class PcmAnalysis(
    val durationMs: Long,
    val totalSamples: Long,
    val nonZeroSamples: Long,
    val windowCount: Int,
    val peakWindowRms: Double,
    val meanWindowRms: Double,
    val activeWindowCount: Int,
    val evaluatedWindowCount: Int,
)

sealed interface CaptureValidation {
    data class Valid(val analysis: PcmAnalysis, val wavBytes: ByteArray) : CaptureValidation
    data class TooShort(val analysis: PcmAnalysis) : CaptureValidation
    data class DeadSilence(val analysis: PcmAnalysis) : CaptureValidation
}

object WavEncoder {
    const val SAMPLE_RATE_HZ = 16_000
    const val CHANNELS = 1
    const val BITS_PER_SAMPLE = 16
    const val BYTES_PER_SAMPLE = 2
    const val BYTES_PER_SECOND = SAMPLE_RATE_HZ * CHANNELS * BYTES_PER_SAMPLE
    const val WINDOW_MS = 20
    const val WINDOW_SAMPLES = SAMPLE_RATE_HZ * WINDOW_MS / 1000 // 320 samples
    const val WINDOW_BYTES = WINDOW_SAMPLES * BYTES_PER_SAMPLE   // 640 bytes
    const val ACCIDENTAL_TAP_MIN_MS = 350L
    const val DEAD_SILENCE_RMS_FLOOR = 0.002 // ~ -54 dBFS
    const val EDGE_TRANSIENT_MARGIN_WINDOWS = 5 // 100 ms excluded from start & end for silence decision
    const val MIN_ACTIVE_SPEECH_WINDOWS = 5     // >= 100 ms of speech-level interior energy required
    const val DEFAULT_SAFETY_CAP_SECONDS = 60
    const val CAP_WARNING_LEAD_MS = 10_000L
    const val INITIAL_RAM_BUFFER_BYTES = 65_536 // ~64 KB initial growing RAM buffer
    const val WAV_HEADER_BYTES = 44

    fun computeWindowRms(
        pcmBytes: ByteArray,
        offset: Int = 0,
        lengthBytes: Int = pcmBytes.size - offset,
    ): Double {
        if (offset < 0 || lengthBytes < BYTES_PER_SAMPLE || offset >= pcmBytes.size) return 0.0
        val usableBytes = minOf(lengthBytes, pcmBytes.size - offset) and 1.inv()
        val sampleCount = usableBytes / BYTES_PER_SAMPLE
        if (sampleCount <= 0) return 0.0

        var sumSquares = 0.0
        var i = offset
        val end = offset + usableBytes
        while (i < end) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble() / 32768.0
            sumSquares += sample * sample
            i += BYTES_PER_SAMPLE
        }
        return sqrt(sumSquares / sampleCount)
    }

    fun countNonZeroSamples(
        pcmBytes: ByteArray,
        offset: Int = 0,
        lengthBytes: Int = pcmBytes.size - offset,
    ): Long {
        if (offset < 0 || lengthBytes < BYTES_PER_SAMPLE || offset >= pcmBytes.size) return 0L
        val usableBytes = minOf(lengthBytes, pcmBytes.size - offset) and 1.inv()
        var nonZero = 0L
        var i = offset
        val end = offset + usableBytes
        while (i < end) {
            if (pcmBytes[i].toInt() != 0 || pcmBytes[i + 1].toInt() != 0) {
                nonZero++
            }
            i += BYTES_PER_SAMPLE
        }
        return nonZero
    }

    fun analyzePcm16Le(
        pcmBytes: ByteArray,
        sampleRateHz: Int = SAMPLE_RATE_HZ,
        silenceRmsFloor: Double = DEAD_SILENCE_RMS_FLOOR,
    ): PcmAnalysis {
        val usableBytes = pcmBytes.size and 1.inv()
        val totalSamples = (usableBytes / BYTES_PER_SAMPLE).toLong()
        if (totalSamples == 0L || sampleRateHz <= 0) {
            return PcmAnalysis(0L, 0L, 0L, 0, 0.0, 0.0, 0, 0)
        }

        val durationMs = (totalSamples * 1000L) / sampleRateHz
        val nonZeroSamples = countNonZeroSamples(pcmBytes, 0, usableBytes)
        val windowBytes = maxOf(BYTES_PER_SAMPLE, (sampleRateHz * WINDOW_MS / 1000) * BYTES_PER_SAMPLE)
        val estimatedWindows = (usableBytes + windowBytes - 1) / windowBytes
        val windowRms = DoubleArray(estimatedWindows)

        var peakRms = 0.0
        var sumRms = 0.0
        var windows = 0
        var offset = 0
        while (offset < usableBytes) {
            val chunkLen = minOf(windowBytes, usableBytes - offset)
            val rms = computeWindowRms(pcmBytes, offset, chunkLen)
            windowRms[windows] = rms
            if (rms > peakRms) peakRms = rms
            sumRms += rms
            windows++
            offset += chunkLen
        }

        val canTrimEdges = windows >= (EDGE_TRANSIENT_MARGIN_WINDOWS * 2 + MIN_ACTIVE_SPEECH_WINDOWS)
        val evalStart = if (canTrimEdges) EDGE_TRANSIENT_MARGIN_WINDOWS else 0
        val evalEnd = if (canTrimEdges) windows - EDGE_TRANSIENT_MARGIN_WINDOWS else windows
        val evaluatedWindows = (evalEnd - evalStart).coerceAtLeast(0)
        var activeWindows = 0
        for (idx in evalStart until evalEnd) {
            if (windowRms[idx] >= silenceRmsFloor) {
                activeWindows++
            }
        }

        return PcmAnalysis(
            durationMs = durationMs,
            totalSamples = totalSamples,
            nonZeroSamples = nonZeroSamples,
            windowCount = windows,
            peakWindowRms = peakRms,
            meanWindowRms = if (windows > 0) sumRms / windows else 0.0,
            activeWindowCount = activeWindows,
            evaluatedWindowCount = evaluatedWindows,
        )
    }

    fun validateAndEncode(
        pcmBytes: ByteArray,
        sampleRateHz: Int = SAMPLE_RATE_HZ,
        minDurationMs: Long = ACCIDENTAL_TAP_MIN_MS,
        silenceRmsFloor: Double = DEAD_SILENCE_RMS_FLOOR,
        minActiveWindows: Int = MIN_ACTIVE_SPEECH_WINDOWS,
    ): CaptureValidation {
        val analysis = analyzePcm16Le(pcmBytes, sampleRateHz, silenceRmsFloor)
        if (analysis.durationMs < minDurationMs) {
            return CaptureValidation.TooShort(analysis)
        }
        if (analysis.activeWindowCount < minActiveWindows) {
            return CaptureValidation.DeadSilence(analysis)
        }
        // Encode full untrimmed PCM bytes so fast speakers are never clipped.
        return CaptureValidation.Valid(
            analysis = analysis,
            wavBytes = encodePcm16LeToWav(pcmBytes, sampleRateHz),
        )
    }

    fun encodePcm16LeToWav(pcmBytes: ByteArray, sampleRateHz: Int = SAMPLE_RATE_HZ): ByteArray {
        val dataSize = pcmBytes.size and 1.inv()
        val byteRate = sampleRateHz * CHANNELS * BYTES_PER_SAMPLE
        val blockAlign = CHANNELS * BYTES_PER_SAMPLE
        val chunkSize = 36 + dataSize

        val out = ByteArray(WAV_HEADER_BYTES + dataSize)
        out[0] = 'R'.code.toByte()
        out[1] = 'I'.code.toByte()
        out[2] = 'F'.code.toByte()
        out[3] = 'F'.code.toByte()
        writeIntLe(out, 4, chunkSize)
        out[8] = 'W'.code.toByte()
        out[9] = 'A'.code.toByte()
        out[10] = 'V'.code.toByte()
        out[11] = 'E'.code.toByte()

        out[12] = 'f'.code.toByte()
        out[13] = 'm'.code.toByte()
        out[14] = 't'.code.toByte()
        out[15] = ' '.code.toByte()
        writeIntLe(out, 16, 16)
        writeShortLe(out, 20, 1)
        writeShortLe(out, 22, CHANNELS)
        writeIntLe(out, 24, sampleRateHz)
        writeIntLe(out, 28, byteRate)
        writeShortLe(out, 32, blockAlign)
        writeShortLe(out, 34, BITS_PER_SAMPLE)

        out[36] = 'd'.code.toByte()
        out[37] = 'a'.code.toByte()
        out[38] = 't'.code.toByte()
        out[39] = 'a'.code.toByte()
        writeIntLe(out, 40, dataSize)

        if (dataSize > 0) {
            System.arraycopy(pcmBytes, 0, out, WAV_HEADER_BYTES, dataSize)
        }
        return out
    }

    private fun writeIntLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}
