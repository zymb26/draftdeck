package io.github.zymb26.draftdeck.voice

import io.github.zymb26.draftdeck.ai.ProviderError
import io.github.zymb26.draftdeck.ai.SttProvider
import io.github.zymb26.draftdeck.ai.SttRequest
import io.github.zymb26.draftdeck.ai.SttResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePipelineControllerTest {

    private class FakeRecorder(
        private val stopPcm: ByteArray = makeValidSpeechPcm(),
        private val stopGate: CompletableDeferred<Unit>? = null,
    ) : AudioRecorderGateway {
        var startCalls = 0
        var stopCalls = 0
        var cancelCalls = 0
        var lastOnCaptureError: ((String) -> Unit)? = null

        override fun startCapture(
            maxDurationMs: Long,
            onProgress: (LiveCaptureStats) -> Unit,
            onAutoCapReached: (CaptureStopResult) -> Unit,
            onCaptureError: (String) -> Unit,
        ): StartCaptureOutcome {
            startCalls++
            lastOnCaptureError = onCaptureError
            return StartCaptureOutcome.Started("Test Remote (BT_SCO #7)", "OK")
        }

        override suspend fun stopAndCollect(): CaptureStopResult {
            stopCalls++
            stopGate?.await()
            return CaptureStopResult(stopPcm, "Test Remote (BT_SCO #7)", "OK", hitSafetyCap = false)
        }

        override fun cancelAndRelease() {
            cancelCalls++
        }
    }

    @Test
    fun blocksRecordingWhenPermissionMissingOrPasswordFieldActive() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorder = FakeRecorder()
            val commits = mutableListOf<String>()
            var missingPermInvoked = false
            val controller = VoicePipelineController(
                scope = scope,
                recorderGateway = recorder,
                sttProvider = object : SttProvider {
                    override val id = "fake"
                    override suspend fun transcribe(request: SttRequest) = SttResult.Success("nope", 1L)
                },
                isPasswordFieldNow = { false },
                onCommitText = { commits.add(it) },
                computeDispatcher = Dispatchers.Unconfined,
            )

            controller.startRecording("test", hasMicPermission = false, isPasswordField = false) {
                missingPermInvoked = true
            }
            assertTrue(missingPermInvoked)
            assertEquals(0, recorder.startCalls)
            assertTrue(controller.state.value is VoiceState.Idle)

            controller.startRecording("test", hasMicPermission = true, isPasswordField = true) {
                missingPermInvoked = false
            }
            assertEquals(0, recorder.startCalls)
            assertEquals(VoiceState.Idle("Voice disabled in password fields"), controller.state.value)
            assertTrue(commits.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun abortsStaleSessionGenerationAndDropsRetainedWav() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorder = FakeRecorder()
            val commits = mutableListOf<String>()
            val pendingStt = CompletableDeferred<SttResult>()
            var sttCancelled = false

            val controller = VoicePipelineController(
                scope = scope,
                recorderGateway = recorder,
                sttProvider = object : SttProvider {
                    override val id = "fake-slow"
                    override suspend fun transcribe(request: SttRequest): SttResult {
                        return try {
                            pendingStt.await()
                        } finally {
                            sttCancelled = true
                        }
                    }
                },
                isPasswordFieldNow = { false },
                onCommitText = { commits.add(it) },
                computeDispatcher = Dispatchers.Unconfined,
            )

            controller.startRecording("On-Screen Mic", hasMicPermission = true, isPasswordField = false) {}
            val genDuringRec = controller.currentGeneration()
            controller.stopRecordingAndTranscribe()

            assertTrue(controller.state.value is VoiceState.Transcribing)
            assertTrue(controller.hasRetainedWav())

            // Simulate Hide / onFinishInputView / field switch while STT is in flight
            controller.abortSession(dropRetainedWav = true, statusMessage = "Ready")
            pendingStt.complete(SttResult.Success("STALE TRANSCRIPT", 100L))

            assertTrue(controller.currentGeneration() > genDuringRec)
            assertTrue(sttCancelled)
            assertFalse(controller.hasRetainedWav())
            assertTrue(commits.isEmpty())
            assertEquals(VoiceState.Idle("Ready"), controller.state.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retainsWavOnRecoverableSttErrorAndCommitsOnRetry() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorder = FakeRecorder()
            val commits = mutableListOf<String>()
            var attempt = 0
            val controller = VoicePipelineController(
                scope = scope,
                recorderGateway = recorder,
                sttProvider = object : SttProvider {
                    override val id = "fake-flaky"
                    override suspend fun transcribe(request: SttRequest): SttResult {
                        attempt++
                        return if (attempt == 1) {
                            SttResult.Failure(ProviderError.RateLimited(15))
                        } else {
                            SttResult.Success("Recovered transcript", 120L)
                        }
                    }
                },
                isPasswordFieldNow = { false },
                onCommitText = { commits.add(it) },
                computeDispatcher = Dispatchers.Unconfined,
            )

            controller.startRecording("Key: KEYCODE_F9", hasMicPermission = true, isPasswordField = false) {}
            controller.stopRecordingAndTranscribe()

            val err = controller.state.value
            assertTrue(err is VoiceState.ErrorRetry)
            assertTrue((err as VoiceState.ErrorRetry).message.contains("15s"))
            assertTrue(controller.hasRetainedWav())
            assertTrue(commits.isEmpty())

            controller.retryLastClip(isPasswordField = false)
            assertEquals(listOf("Recovered transcript"), commits)
            assertFalse(controller.hasRetainedWav())
            assertTrue(controller.state.value is VoiceState.Committed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rapidDoubleStopIsIdempotentAndDoesNotDropClip() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val stopGate = CompletableDeferred<Unit>()
            val recorder = FakeRecorder(stopGate = stopGate)
            val commits = mutableListOf<String>()
            val controller = VoicePipelineController(
                scope = scope,
                recorderGateway = recorder,
                sttProvider = object : SttProvider {
                    override val id = "fake-ok"
                    override suspend fun transcribe(request: SttRequest) =
                        SttResult.Success("Double stop safe", 95L)
                },
                isPasswordFieldNow = { false },
                onCommitText = { commits.add(it) },
                computeDispatcher = Dispatchers.Unconfined,
            )

            controller.startRecording("On-Screen Mic", hasMicPermission = true, isPasswordField = false) {}
            // Rapid duplicate stop while stopAndCollect() is suspended on stopGate
            controller.stopRecordingAndTranscribe()
            controller.stopRecordingAndTranscribe()
            assertEquals(1, recorder.stopCalls)

            stopGate.complete(Unit)

            assertEquals(listOf("Double stop safe"), commits)
            assertTrue(controller.state.value is VoiceState.Committed)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun recoversCleanlyToIdleWhenAudioReadErrorsMidRecording() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val recorder = FakeRecorder()
            val commits = mutableListOf<String>()
            val controller = VoicePipelineController(
                scope = scope,
                recorderGateway = recorder,
                sttProvider = object : SttProvider {
                    override val id = "fake-unused"
                    override suspend fun transcribe(request: SttRequest) =
                        SttResult.Success("unused", 1L)
                },
                isPasswordFieldNow = { false },
                onCommitText = { commits.add(it) },
                computeDispatcher = Dispatchers.Unconfined,
            )

            controller.startRecording("On-Screen Mic", hasMicPermission = true, isPasswordField = false) {}
            assertTrue(controller.state.value is VoiceState.Recording)

            recorder.lastOnCaptureError?.invoke("read() error code -3")

            assertEquals(
                VoiceState.Idle("Mic read failed: read() error code -3"),
                controller.state.value,
            )
            assertEquals("read() error code -3", controller.diagnostics.value.audioInitNote)
            assertTrue(commits.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    companion object {
        private fun makeValidSpeechPcm(): ByteArray {
            // 500 ms at 16 kHz = 8000 samples, amplitude 4000 (~0.122 RMS)
            val out = ByteArray(8000 * 2)
            val lo = (4000 and 0xFF).toByte()
            val hi = ((4000 ushr 8) and 0xFF).toByte()
            for (i in 0 until 8000) {
                out[i * 2] = lo
                out[i * 2 + 1] = hi
            }
            return out
        }
    }
}
