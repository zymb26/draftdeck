package io.github.zymb26.draftdeck.voice

import io.github.zymb26.draftdeck.ai.ProviderError
import io.github.zymb26.draftdeck.ai.SttProvider
import io.github.zymb26.draftdeck.ai.SttRequest
import io.github.zymb26.draftdeck.ai.SttResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

class VoicePipelineController(
    private val scope: CoroutineScope,
    private val recorderGateway: AudioRecorderGateway,
    private val sttProvider: SttProvider,
    private val isPasswordFieldNow: () -> Boolean,
    private val onCommitText: (String) -> Unit,
    private val maxDurationMs: Long = WavEncoder.DEFAULT_SAFETY_CAP_SECONDS * 1000L,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val sessionGen = AtomicLong(0L)
    private var activeJob: Job? = null
    private var activeRecordingGen: Long = -1L
    private var stoppingGen: Long = -1L

    private var retainedWavBytes: ByteArray? = null
    private var retainedDurationMs: Long = 0L

    private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle())
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    private val _diagnostics = MutableStateFlow(VoiceDiagnostics())
    val diagnostics: StateFlow<VoiceDiagnostics> = _diagnostics.asStateFlow()

    fun currentGeneration(): Long = sessionGen.get()

    fun hasRetainedWav(): Boolean = retainedWavBytes != null

    fun recordCapturedKey(summary: String) {
        _diagnostics.value = _diagnostics.value.copy(lastCapturedKey = summary)
    }

    fun toggleRecording(
        triggerSource: String,
        hasMicPermission: Boolean,
        isPasswordField: Boolean,
        onMissingPermission: () -> Unit,
    ) {
        when (_state.value) {
            is VoiceState.Recording -> stopRecordingAndTranscribe()
            is VoiceState.Transcribing,
            is VoiceState.Polishing,
            -> Unit
            is VoiceState.Idle,
            is VoiceState.Committed,
            is VoiceState.ErrorRetry,
            -> startRecording(
                triggerSource = triggerSource,
                hasMicPermission = hasMicPermission,
                isPasswordField = isPasswordField,
                onMissingPermission = onMissingPermission,
            )
        }
    }

    fun startRecording(
        triggerSource: String,
        hasMicPermission: Boolean,
        isPasswordField: Boolean,
        onMissingPermission: () -> Unit,
    ) {
        _diagnostics.value = _diagnostics.value.copy(lastTriggerSource = triggerSource)

        if (isPasswordField || isPasswordFieldNow()) {
            abortSession(dropRetainedWav = true, statusMessage = "Voice disabled in password fields")
            return
        }

        if (!hasMicPermission) {
            _state.value = VoiceState.Idle("Microphone permission required")
            onMissingPermission()
            return
        }

        activeJob?.cancel()
        activeJob = null
        retainedWavBytes = null
        retainedDurationMs = 0L

        val gen = sessionGen.incrementAndGet()
        activeRecordingGen = gen
        stoppingGen = -1L

        val outcome = recorderGateway.startCapture(
            maxDurationMs = maxDurationMs,
            onProgress = { stats ->
                scope.launch {
                    if (gen != sessionGen.get() || activeRecordingGen != gen || stoppingGen == gen) return@launch
                    if (_state.value !is VoiceState.Recording) return@launch
                    _diagnostics.value = _diagnostics.value.copy(
                        routedDevice = stats.routedDevice,
                        audioInitNote = stats.audioInitNote,
                        nonZeroSamples = stats.nonZeroSamples,
                        totalSamples = stats.totalSamples,
                        durationMs = stats.elapsedMs,
                        liveWindowRms = stats.liveWindowRms,
                        peakWindowRms = stats.peakWindowRms,
                        meanWindowRms = stats.meanWindowRms,
                    )
                    _state.value = VoiceState.Recording(
                        elapsedMs = stats.elapsedMs,
                        remainingCapMs = stats.remainingCapMs,
                        isCapWarning = stats.remainingCapMs <= WavEncoder.CAP_WARNING_LEAD_MS,
                        liveRms = stats.liveWindowRms,
                    )
                }
            },
            onAutoCapReached = { stopResult ->
                scope.launch {
                    if (gen != sessionGen.get() || activeRecordingGen != gen || stoppingGen == gen) return@launch
                    stoppingGen = gen
                    activeJob = scope.launch {
                        processCapturedAudio(gen, stopResult)
                    }
                }
            },
            onCaptureError = { reason ->
                scope.launch {
                    if (gen != sessionGen.get() || activeRecordingGen != gen) return@launch
                    activeRecordingGen = -1L
                    stoppingGen = -1L
                    activeJob = null
                    _diagnostics.value = _diagnostics.value.copy(audioInitNote = reason)
                    _state.value = VoiceState.Idle("Mic read failed: $reason")
                }
            },
        )

        when (outcome) {
            is StartCaptureOutcome.Started -> {
                _diagnostics.value = _diagnostics.value.copy(
                    routedDevice = outcome.routedDevice,
                    audioInitNote = outcome.audioInitNote,
                    nonZeroSamples = 0L,
                    totalSamples = 0L,
                    durationMs = 0L,
                    liveWindowRms = 0.0,
                    peakWindowRms = 0.0,
                    meanWindowRms = 0.0,
                    activeWindowCount = 0,
                    evaluatedWindowCount = 0,
                )
                _state.value = VoiceState.Recording(
                    elapsedMs = 0L,
                    remainingCapMs = maxDurationMs,
                    isCapWarning = maxDurationMs <= WavEncoder.CAP_WARNING_LEAD_MS,
                    liveRms = 0.0,
                )
            }
            is StartCaptureOutcome.Failed -> {
                activeRecordingGen = -1L
                stoppingGen = -1L
                _diagnostics.value = _diagnostics.value.copy(audioInitNote = outcome.reason)
                _state.value = VoiceState.Idle("Mic start failed: ${outcome.reason}")
            }
        }
    }

    fun stopRecordingAndTranscribe() {
        if (_state.value !is VoiceState.Recording) return
        val gen = activeRecordingGen
        if (gen <= 0L || gen != sessionGen.get()) return
        if (stoppingGen == gen) return
        stoppingGen = gen

        activeJob = scope.launch {
            val stopResult = recorderGateway.stopAndCollect()
            if (gen != sessionGen.get() || activeRecordingGen != gen) return@launch
            processCapturedAudio(gen, stopResult)
        }
    }

    fun retryLastClip(isPasswordField: Boolean) {
        if (isPasswordField || isPasswordFieldNow()) {
            abortSession(dropRetainedWav = true, statusMessage = "Voice disabled in password fields")
            return
        }
        val wav = retainedWavBytes ?: return
        val durationMs = retainedDurationMs

        activeJob?.cancel()
        val gen = sessionGen.incrementAndGet()
        activeRecordingGen = -1L
        stoppingGen = -1L
        _state.value = VoiceState.Transcribing(durationMs = durationMs, isRetry = true)
        activeJob = scope.launch {
            runSttRequest(gen = gen, wavBytes = wav, durationMs = durationMs)
        }
    }

    fun dismissError() {
        abortSession(dropRetainedWav = true, statusMessage = "Ready")
    }

    fun abortSession(dropRetainedWav: Boolean, statusMessage: String = "Ready") {
        sessionGen.incrementAndGet()
        activeRecordingGen = -1L
        stoppingGen = -1L
        activeJob?.cancel()
        activeJob = null
        recorderGateway.cancelAndRelease()
        if (dropRetainedWav) {
            retainedWavBytes = null
            retainedDurationMs = 0L
        }
        _state.value = VoiceState.Idle(statusMessage)
    }

    private suspend fun processCapturedAudio(gen: Long, stopResult: CaptureStopResult) {
        if (gen != sessionGen.get() || activeRecordingGen != gen) return
        activeRecordingGen = -1L
        stoppingGen = -1L

        if (isPasswordFieldNow()) {
            abortSession(dropRetainedWav = true, statusMessage = "Voice disabled in password fields")
            return
        }

        val validation = withContext(computeDispatcher) {
            WavEncoder.validateAndEncode(stopResult.pcmBytes)
        }

        if (gen != sessionGen.get()) return
        if (isPasswordFieldNow()) {
            abortSession(dropRetainedWav = true, statusMessage = "Voice disabled in password fields")
            return
        }

        when (validation) {
            is CaptureValidation.TooShort -> {
                updateDiagnosticsFromAnalysis(stopResult, validation.analysis)
                retainedWavBytes = null
                retainedDurationMs = 0L
                _state.value = VoiceState.Idle(
                    "Cancelled (<${WavEncoder.ACCIDENTAL_TAP_MIN_MS} ms tap: ${validation.analysis.durationMs} ms)",
                )
            }
            is CaptureValidation.DeadSilence -> {
                updateDiagnosticsFromAnalysis(stopResult, validation.analysis)
                retainedWavBytes = null
                retainedDurationMs = 0L
                _state.value = VoiceState.Idle(
                    String.format(
                        Locale.US,
                        "No speech detected (active %d/%d < %d @ %.3f; peak %.4f)",
                        validation.analysis.activeWindowCount,
                        validation.analysis.evaluatedWindowCount,
                        WavEncoder.MIN_ACTIVE_SPEECH_WINDOWS,
                        WavEncoder.DEAD_SILENCE_RMS_FLOOR,
                        validation.analysis.peakWindowRms,
                    ),
                )
            }
            is CaptureValidation.Valid -> {
                updateDiagnosticsFromAnalysis(stopResult, validation.analysis)
                retainedWavBytes = validation.wavBytes
                retainedDurationMs = validation.analysis.durationMs
                _state.value = VoiceState.Transcribing(durationMs = validation.analysis.durationMs)
                runSttRequest(
                    gen = gen,
                    wavBytes = validation.wavBytes,
                    durationMs = validation.analysis.durationMs,
                )
            }
        }
    }

    private suspend fun runSttRequest(gen: Long, wavBytes: ByteArray, durationMs: Long) {
        val result = try {
            sttProvider.transcribe(SttRequest(wavBytes = wavBytes, durationMs = durationMs))
        } catch (ce: CancellationException) {
            throw ce
        }

        if (gen != sessionGen.get()) return
        if (isPasswordFieldNow()) {
            abortSession(dropRetainedWav = true, statusMessage = "Voice disabled in password fields")
            return
        }

        when (result) {
            is SttResult.Success -> {
                val cleanText = result.transcript.trim()
                retainedWavBytes = null
                retainedDurationMs = 0L
                if (cleanText.isEmpty()) {
                    _state.value = VoiceState.Idle("No speech transcribed")
                } else {
                    onCommitText(cleanText)
                    _state.value = VoiceState.Committed(
                        transcript = cleanText,
                        latencyMs = result.latencyMs,
                    )
                }
            }
            is SttResult.Failure -> {
                val canOpenSettings = result.error is ProviderError.Unauthorized ||
                    result.error is ProviderError.MissingApiKey
                _state.value = VoiceState.ErrorRetry(
                    error = result.error,
                    message = formatErrorMessage(result.error),
                    canOpenSettings = canOpenSettings,
                )
            }
        }
    }

    private fun updateDiagnosticsFromAnalysis(stopResult: CaptureStopResult, analysis: PcmAnalysis) {
        _diagnostics.value = _diagnostics.value.copy(
            routedDevice = stopResult.routedDevice,
            audioInitNote = if (stopResult.hitSafetyCap) "${stopResult.audioInitNote} [CAP]" else stopResult.audioInitNote,
            nonZeroSamples = analysis.nonZeroSamples,
            totalSamples = analysis.totalSamples,
            durationMs = analysis.durationMs,
            peakWindowRms = analysis.peakWindowRms,
            meanWindowRms = analysis.meanWindowRms,
            activeWindowCount = analysis.activeWindowCount,
            evaluatedWindowCount = analysis.evaluatedWindowCount,
        )
    }

    private fun formatErrorMessage(error: ProviderError): String {
        return when (error) {
            ProviderError.MissingApiKey -> "Add Groq API key in Settings"
            ProviderError.Unauthorized -> "API key rejected (401/403) — check Settings"
            is ProviderError.RateLimited -> {
                val sec = error.retryAfterSeconds
                if (sec != null) "Rate limit — retry in ${sec}s" else "Rate limit (429) — retry shortly"
            }
            ProviderError.Timeout -> "STT timed out — WAV retained in RAM"
            ProviderError.NetworkOffline -> "Network offline — WAV retained in RAM"
            is ProviderError.HttpError -> "HTTP ${error.code}${error.message?.let { ": $it" }.orEmpty()}"
            is ProviderError.ParseError -> "STT response parse error — WAV retained"
        }
    }
}
