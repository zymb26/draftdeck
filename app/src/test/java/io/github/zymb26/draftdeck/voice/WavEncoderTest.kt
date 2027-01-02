package io.github.zymb26.draftdeck.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavEncoderTest {

    @Test
    fun encodesStandard16kMono16BitRiffWavHeader() {
        val pcm = makeConstantAmplitudePcm(sampleCount = 6400, amplitude = 2000) // 400 ms
        val wav = WavEncoder.encodePcm16LeToWav(pcm)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, buf.getInt(4))
        assertEquals(16, buf.getInt(16))
        assertEquals(1.toShort(), buf.getShort(20))
        assertEquals(1.toShort(), buf.getShort(22))
        assertEquals(16_000, buf.getInt(24))
        assertEquals(32_000, buf.getInt(28))
        assertEquals(2.toShort(), buf.getShort(32))
        assertEquals(16.toShort(), buf.getShort(34))
        assertEquals(pcm.size, buf.getInt(40))

        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun enforces350msAccidentalTapGuard() {
        val tooShort = WavEncoder.validateAndEncode(makeConstantAmplitudePcm(5584, 4000)) // 349 ms
        assertTrue(tooShort is CaptureValidation.TooShort)
        assertEquals(349L, (tooShort as CaptureValidation.TooShort).analysis.durationMs)

        val valid = WavEncoder.validateAndEncode(makeConstantAmplitudePcm(5600, 4000)) // 350 ms
        assertTrue(valid is CaptureValidation.Valid)
        assertEquals(350L, (valid as CaptureValidation.Valid).analysis.durationMs)
    }

    @Test
    fun rejectsZerosQuietHumAndBriefMidClipClickTransientsAsDeadSilence() {
        // 500 ms all zeros -> dead silence
        val zeros = ByteArray(16_000)
        val zeroResult = WavEncoder.validateAndEncode(zeros)
        assertTrue(zeroResult is CaptureValidation.DeadSilence)
        val zeroAnalysis = (zeroResult as CaptureValidation.DeadSilence).analysis
        assertEquals(0L, zeroAnalysis.nonZeroSamples)
        assertEquals(0, zeroAnalysis.activeWindowCount)
        assertEquals(15, zeroAnalysis.evaluatedWindowCount)
        assertEquals(0.0, zeroAnalysis.peakWindowRms, 1e-6)
        assertEquals(0.0, zeroAnalysis.meanWindowRms, 1e-6)

        // 500 ms low hum (amp 50 -> RMS ~0.001526 < 0.002) -> dead silence
        val quietHum = makeConstantAmplitudePcm(sampleCount = 8000, amplitude = 50)
        val quietResult = WavEncoder.validateAndEncode(quietHum)
        assertTrue(quietResult is CaptureValidation.DeadSilence)
        assertEquals(0, (quietResult as CaptureValidation.DeadSilence).analysis.activeWindowCount)
        assertTrue(quietResult.analysis.peakWindowRms < 0.002)

        // Single 20 ms click spike (amp 3277 -> RMS ~0.10) in middle of 500 ms silence -> dead silence
        val singleClick = makeClipWithActiveWindows(totalWindows = 25, activeWindowIndices = listOf(12), amplitude = 3277)
        val singleClickResult = WavEncoder.validateAndEncode(singleClick)
        assertTrue(singleClickResult is CaptureValidation.DeadSilence)
        val singleAnalysis = (singleClickResult as CaptureValidation.DeadSilence).analysis
        assertEquals(25, singleAnalysis.windowCount)
        assertEquals(15, singleAnalysis.evaluatedWindowCount)
        assertEquals(1, singleAnalysis.activeWindowCount)
        assertEquals(0.10, singleAnalysis.peakWindowRms, 0.001)
        assertEquals(0.10 / 25.0, singleAnalysis.meanWindowRms, 0.0005)

        // 40 ms (2-window) click/handling spike in middle of 500 ms silence -> dead silence
        val doubleClick = makeClipWithActiveWindows(totalWindows = 25, activeWindowIndices = listOf(12, 13), amplitude = 3277)
        val doubleClickResult = WavEncoder.validateAndEncode(doubleClick)
        assertTrue(doubleClickResult is CaptureValidation.DeadSilence)
        assertEquals(2, (doubleClickResult as CaptureValidation.DeadSilence).analysis.activeWindowCount)
    }

    @Test
    fun ignoresLoudStartAndStopEdgeClicksWithin100msMargin() {
        // 1.0 s clip (50 windows): loud clicks across first 100 ms (0..4) and last 100 ms (45..49), silent interior
        val edgeWindows = (0..4).toList() + (45..49).toList()
        val edgeClickPcm = makeClipWithActiveWindows(totalWindows = 50, activeWindowIndices = edgeWindows, amplitude = 8000)

        val result = WavEncoder.validateAndEncode(edgeClickPcm)
        assertTrue(result is CaptureValidation.DeadSilence)
        val analysis = (result as CaptureValidation.DeadSilence).analysis
        assertEquals(50, analysis.windowCount)
        assertEquals(40, analysis.evaluatedWindowCount)
        assertEquals(0, analysis.activeWindowCount)
        assertTrue(analysis.peakWindowRms > 0.2)
    }

    @Test
    fun acceptsSustainedInteriorSpeechAndPreservesUntrimmedWavPayload() {
        // 500 ms clip (25 windows): 5 active interior windows (10..14) = 100 ms of speech energy -> Valid
        val speechPcm = makeClipWithActiveWindows(
            totalWindows = 25,
            activeWindowIndices = listOf(10, 11, 12, 13, 14),
            amplitude = 3277,
        )
        val result = WavEncoder.validateAndEncode(speechPcm)
        assertTrue(result is CaptureValidation.Valid)
        val valid = result as CaptureValidation.Valid
        assertEquals(5, valid.analysis.activeWindowCount)
        assertEquals(15, valid.analysis.evaluatedWindowCount)
        assertEquals(0.10, valid.analysis.peakWindowRms, 0.001)
        // Full untrimmed PCM payload must remain intact inside the encoded WAV
        assertEquals(WavEncoder.WAV_HEADER_BYTES + speechPcm.size, valid.wavBytes.size)
        assertArrayEquals(speechPcm, valid.wavBytes.copyOfRange(WavEncoder.WAV_HEADER_BYTES, valid.wavBytes.size))
    }

    @Test
    fun handlesNegative16BitSamplesIncludingShortMinValue() {
        // Short.MIN_VALUE = -32768 -> normalized -1.0 -> RMS = 1.0
        val minValPcm = makeConstantAmplitudePcm(sampleCount = 6400, amplitude = Short.MIN_VALUE)
        val minResult = WavEncoder.validateAndEncode(minValPcm)
        assertTrue(minResult is CaptureValidation.Valid)
        val minAnalysis = (minResult as CaptureValidation.Valid).analysis
        assertEquals(6400L, minAnalysis.nonZeroSamples)
        assertEquals(1.0, minAnalysis.peakWindowRms, 1e-6)
        assertEquals(1.0, minAnalysis.meanWindowRms, 1e-6)

        // Alternating -4096 and +4096 -> normalized +/-0.125 -> RMS = 0.125
        val altPcm = ByteArray(6400 * 2)
        for (i in 0 until 6400) {
            val s: Short = if (i % 2 == 0) (-4096).toShort() else 4096.toShort()
            altPcm[i * 2] = (s.toInt() and 0xFF).toByte()
            altPcm[i * 2 + 1] = ((s.toInt() ushr 8) and 0xFF).toByte()
        }
        val altAnalysis = WavEncoder.analyzePcm16Le(altPcm)
        assertEquals(6400L, altAnalysis.nonZeroSamples)
        assertEquals(0.125, altAnalysis.peakWindowRms, 1e-6)
        assertEquals(0.125, altAnalysis.meanWindowRms, 1e-6)
    }

    private fun makeClipWithActiveWindows(
        totalWindows: Int,
        activeWindowIndices: List<Int>,
        amplitude: Short,
    ): ByteArray {
        val out = ByteArray(totalWindows * WavEncoder.WINDOW_BYTES)
        val lo = (amplitude.toInt() and 0xFF).toByte()
        val hi = ((amplitude.toInt() ushr 8) and 0xFF).toByte()
        for (windowIdx in activeWindowIndices) {
            val base = windowIdx * WavEncoder.WINDOW_BYTES
            for (s in 0 until WavEncoder.WINDOW_SAMPLES) {
                out[base + s * 2] = lo
                out[base + s * 2 + 1] = hi
            }
        }
        return out
    }

    private fun makeConstantAmplitudePcm(sampleCount: Int, amplitude: Short): ByteArray {
        val out = ByteArray(sampleCount * 2)
        val lo = (amplitude.toInt() and 0xFF).toByte()
        val hi = ((amplitude.toInt() ushr 8) and 0xFF).toByte()
        for (i in 0 until sampleCount) {
            out[i * 2] = lo
            out[i * 2 + 1] = hi
        }
        return out
    }
}
