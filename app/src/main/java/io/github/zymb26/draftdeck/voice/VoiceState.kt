package io.github.zymb26.draftdeck.voice

import io.github.zymb26.draftdeck.ai.ProviderError

sealed interface VoiceState {
    data class Idle(val statusMessage: String = "Ready") : VoiceState

    data class Recording(
        val elapsedMs: Long,
        val remainingCapMs: Long,
        val isCapWarning: Boolean,
        val liveRms: Double,
    ) : VoiceState

    data class Transcribing(
        val durationMs: Long,
        val isRetry: Boolean = false,
    ) : VoiceState

    data class Polishing(
        val rawTranscript: String,
    ) : VoiceState

    data class Committed(
        val transcript: String,
        val latencyMs: Long,
    ) : VoiceState

    data class ErrorRetry(
        val error: ProviderError,
        val message: String,
        val canOpenSettings: Boolean,
    ) : VoiceState
}

data class VoiceDiagnostics(
    val routedDevice: String = "none",
    val audioSource: String = "VOICE_RECOGNITION",
    val audioInitNote: String = "idle",
    val nonZeroSamples: Long = 0L,
    val totalSamples: Long = 0L,
    val durationMs: Long = 0L,
    val liveWindowRms: Double = 0.0,
    val peakWindowRms: Double = 0.0,
    val meanWindowRms: Double = 0.0,
    val activeWindowCount: Int = 0,
    val evaluatedWindowCount: Int = 0,
    val lastTriggerSource: String = "none",
    val lastCapturedKey: String = "none",
)
