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
    fun computes20msPeakAndMeanRmsAndEnforcesSilenceFloor() {
        // 500 ms all zeros -> dead silence
        val zeros = ByteArray(16_000)
        val zeroResult = WavEncoder.validateAndEncode(zeros)
        assertTrue(zeroResult is CaptureValidation.DeadSilence)
        val zeroAnalysis = (zeroResult as CaptureValidation.DeadSilence).analysis
        assertEquals(0L, zeroAnalysis.nonZeroSamples)
        assertEquals(0.0, zeroAnalysis.peakWindowRms, 1e-6)
        assertEquals(0.0, zeroAnalysis.meanWindowRms, 1e-6)

        // 500 ms low hum (amp 50 -> RMS ~0.001526 < 0.002) -> dead silence
        val quietHum = makeConstantAmplitudePcm(sampleCount = 8000, amplitude = 50)
        val quietResult = WavEncoder.validateAndEncode(quietHum)
        assertTrue(quietResult is CaptureValidation.DeadSilence)
        assertTrue((quietResult as CaptureValidation.DeadSilence).analysis.peakWindowRms < 0.002)

        // 500 ms (25 x 20 ms windows): 1 active window (amp 3277 -> RMS ~0.10) + 24 silent windows
        val burstPcm = ByteArray(8000 * 2)
        val windowSamples = WavEncoder.WINDOW_SAMPLES
        for (i in 0 until windowSamples) {
            burstPcm[i * 2] = (3277 and 0xFF).toByte()
            burstPcm[i * 2 + 1] = ((3277 ushr 8) and 0xFF).toByte()
        }
        val burstResult = WavEncoder.validateAndEncode(burstPcm)
        assertTrue(burstResult is CaptureValidation.Valid)
        val burstAnalysis = (burstResult as CaptureValidation.Valid).analysis
        assertEquals(25, burstAnalysis.windowCount)
        assertEquals(windowSamples.toLong(), burstAnalysis.nonZeroSamples)
        assertEquals(0.10, burstAnalysis.peakWindowRms, 0.001)
        assertEquals(0.10 / 25.0, burstAnalysis.meanWindowRms, 0.0005)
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
