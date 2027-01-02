package io.github.zymb26.draftdeck.ime

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.github.zymb26.draftdeck.BuildConfig
import io.github.zymb26.draftdeck.DraftDeckApplication
import io.github.zymb26.draftdeck.data.SpikeKeyStore
import io.github.zymb26.draftdeck.settings.PermissionTrampolineActivity
import io.github.zymb26.draftdeck.settings.SettingsActivity
import io.github.zymb26.draftdeck.voice.AudioCaptureEngine
import io.github.zymb26.draftdeck.voice.VoiceDiagnostics
import io.github.zymb26.draftdeck.voice.VoicePipelineController
import io.github.zymb26.draftdeck.voice.VoiceState
import io.github.zymb26.draftdeck.voice.WavEncoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

class TvKeyboardService : InputMethodService() {

    private data class FieldSignature(
        val packageName: String?,
        val fieldId: Int,
        val isPassword: Boolean,
        val inputType: Int,
        val imeOptions: Int,
        val fieldName: String?,
        val hintText: String?,
    )

    private data class DeckAction(
        val label: String,
        val accentColor: Int = 0xFF1E293B.toInt(),
        val onClick: () -> Unit,
    )

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var voicePipeline: VoicePipelineController
    private var keyStatusLabel: String = "checking..."

    private var rootContainer: FrameLayout? = null
    private var floatingCard: LinearLayout? = null
    private var statusView: TextView? = null
    private var telemetryView: TextView? = null
    private var buttonRow: LinearLayout? = null
    private val actionButtons = mutableListOf<TextView>()
    private val swallowedDownKeyCodes = mutableSetOf<Int>()
    private val touchRect = Rect()
    private val cardWindowLoc = IntArray(2)
    private var virtualFocusIndex = 0
    private var activeField: FieldSignature? = null
    private var currentRowSignature: String = ""
    private var voiceReceiverRegistered = false

    private val voiceToggleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_VOICE_TOGGLE) return
            if (!isInputViewShown) return
            if (activeField?.isPassword == true) {
                voicePipeline.abortSession(
                    dropRetainedWav = true,
                    statusMessage = "Voice disabled in password fields",
                )
                return
            }
            triggerVoiceToggle("Broadcast: ACTION_VOICE_TOGGLE")
        }
    }

    override fun onCreate() {
        super.onCreate()
        applyBackDispositionGuard()

        val app = application as DraftDeckApplication
        voicePipeline = VoicePipelineController(
            scope = serviceScope,
            recorderGateway = AudioCaptureEngine(applicationContext),
            sttProvider = app.groqSttProvider,
            isPasswordFieldNow = { activeField?.isPassword == true },
            onCommitText = { transcript ->
                currentInputConnection?.commitText(transcript, 1)
            },
        )

        serviceScope.launch {
            voicePipeline.state.collect { state -> renderPipelineState(state) }
        }
        serviceScope.launch {
            voicePipeline.diagnostics.collect { diag -> renderDiagnostics(diag) }
        }
        serviceScope.launch {
            app.spikeKeyStore.groqApiKeyFlow.collect { key ->
                keyStatusLabel = SpikeKeyStore.maskKey(key)
                renderDiagnostics(voicePipeline.diagnostics.value)
            }
        }
    }

    override fun onDestroy() {
        swallowedDownKeyCodes.clear()
        unregisterVoiceToggleReceiver()
        if (::voicePipeline.isInitialized) {
            voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Destroyed")
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean = true

    override fun onCreateInputView(): View {
        actionButtons.clear()
        currentRowSignature = ""

        val root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.TRANSPARENT)
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 18, 24, 18)
            background = buildCardBackground(0xFF334155.toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                bottomMargin = 32
            }
        }

        val title = TextView(this).apply {
            text = "DraftDeck Mic Spike (${BuildConfig.VERSION_NAME})"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
            setTypeface(typeface, Typeface.BOLD)
        }

        val status = TextView(this).apply {
            text = "Ready"
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 17f)
            setPadding(0, 6, 0, 10)
        }
        statusView = status

        val telemetry = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextColor(0xFF94A3B8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f)
            setPadding(14, 10, 14, 10)
            background = GradientDrawable().apply {
                setColor(0xCC0B1120.toInt())
                cornerRadius = 10f
                setStroke(1, 0xFF1E293B.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = 14
            }
        }
        telemetryView = telemetry

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        buttonRow = row

        card.addView(title)
        card.addView(status)
        card.addView(telemetry)
        card.addView(row)
        root.addView(card)

        rootContainer = root
        floatingCard = card

        renderPipelineState(voicePipeline.state.value)
        renderDiagnostics(voicePipeline.diagnostics.value)

        return root
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val isPassword = isPasswordField(attribute)
        val nextField = FieldSignature(
            packageName = attribute?.packageName,
            fieldId = attribute?.fieldId ?: 0,
            isPassword = isPassword,
            inputType = attribute?.inputType ?: 0,
            imeOptions = attribute?.imeOptions ?: 0,
            fieldName = attribute?.fieldName,
            hintText = attribute?.hintText?.toString(),
        )
        val realFieldSwitch = !restarting || nextField != activeField
        activeField = nextField

        if (isPassword) {
            voicePipeline.abortSession(
                dropRetainedWav = true,
                statusMessage = "Voice disabled in password fields",
            )
        } else if (realFieldSwitch) {
            voicePipeline.abortSession(
                dropRetainedWav = true,
                statusMessage = "Ready • ${attribute?.packageName ?: "unknown app"}",
            )
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        applyBackDispositionGuard()
        registerVoiceToggleReceiver()
        if (activeField?.isPassword == true) {
            voicePipeline.abortSession(
                dropRetainedWav = true,
                statusMessage = "Voice disabled in password fields",
            )
        }
        renderPipelineState(voicePipeline.state.value)
        renderDiagnostics(voicePipeline.diagnostics.value)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        unregisterVoiceToggleReceiver()
        voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Ready")
        super.onFinishInputView(finishingInput)
    }

    override fun onWindowHidden() {
        unregisterVoiceToggleReceiver()
        voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Ready")
        super.onWindowHidden()
    }

    override fun onFinishInput() {
        voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Ready")
        super.onFinishInput()
    }

    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        val root = rootContainer ?: return
        val card = floatingCard ?: return
        val fullHeight = (window?.window?.decorView?.height ?: root.height).takeIf { it > 0 } ?: root.height

        outInsets.contentTopInsets = fullHeight
        outInsets.visibleTopInsets = fullHeight
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION

        if (card.width > 0 && card.height > 0) {
            card.getLocationInWindow(cardWindowLoc)
            touchRect.set(
                cardWindowLoc[0],
                cardWindowLoc[1],
                cardWindowLoc[0] + card.width,
                cardWindowLoc[1] + card.height,
            )
            outInsets.touchableRegion.set(touchRect)
        } else {
            outInsets.touchableRegion.setEmpty()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!isInputViewShown) {
            // Clear any stale entry if an earlier key-up was lost across a focus jump.
            swallowedDownKeyCodes.remove(keyCode)
            return super.onKeyDown(keyCode, event)
        }

        if (!isNavKey(keyCode)) {
            voicePipeline.recordCapturedKey(
                "${KeyEvent.keyCodeToString(keyCode)} ($keyCode) DOWN r=${event?.repeatCount ?: 0}",
            )
        }

        if (keyCode == KeyEvent.KEYCODE_F9) {
            if (activeField?.isPassword == true) {
                swallowedDownKeyCodes.remove(keyCode)
                return super.onKeyDown(keyCode, event)
            }
            swallowedDownKeyCodes.add(keyCode)
            if ((event?.repeatCount ?: 0) == 0) {
                triggerVoiceToggle("Key: KEYCODE_F9")
            }
            return true
        }

        if (isPhysicalMicKey(keyCode)) {
            swallowedDownKeyCodes.add(keyCode)
            if (activeField?.isPassword == true) {
                voicePipeline.abortSession(
                    dropRetainedWav = true,
                    statusMessage = "Voice disabled in password fields",
                )
            } else if ((event?.repeatCount ?: 0) == 0) {
                triggerVoiceToggle("Key: ${KeyEvent.keyCodeToString(keyCode)}")
            }
            return true
        }

        if (actionButtons.isEmpty()) return super.onKeyDown(keyCode, event)

        return when (keyCode) {
            KeyEvent.KEYCODE_BACK -> {
                swallowedDownKeyCodes.add(keyCode)
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                swallowedDownKeyCodes.add(keyCode)
                virtualFocusIndex = (virtualFocusIndex - 1 + actionButtons.size) % actionButtons.size
                renderVirtualFocus()
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                swallowedDownKeyCodes.add(keyCode)
                virtualFocusIndex = (virtualFocusIndex + 1) % actionButtons.size
                renderVirtualFocus()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                swallowedDownKeyCodes.add(keyCode)
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // Record before performClick() so Hide/Settings/Switch KB never leaks KEY_UP after hiding.
                swallowedDownKeyCodes.add(keyCode)
                if ((event?.repeatCount ?: 0) == 0) {
                    actionButtons[virtualFocusIndex].performClick()
                }
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (swallowedDownKeyCodes.remove(keyCode)) {
            if (isInputViewShown && !isNavKey(keyCode)) {
                voicePipeline.recordCapturedKey("${KeyEvent.keyCodeToString(keyCode)} ($keyCode) UP")
            }
            return true
        }

        if (!isInputViewShown) return super.onKeyUp(keyCode, event)

        if (!isNavKey(keyCode)) {
            voicePipeline.recordCapturedKey("${KeyEvent.keyCodeToString(keyCode)} ($keyCode) UP")
        }

        if (keyCode == KeyEvent.KEYCODE_F9) {
            return if (activeField?.isPassword == true) super.onKeyUp(keyCode, event) else true
        }

        if (isPhysicalMicKey(keyCode)) return true

        return when (keyCode) {
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> true
            else -> super.onKeyUp(keyCode, event)
        }
    }

    private fun triggerVoiceToggle(triggerSource: String) {
        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        voicePipeline.toggleRecording(
            triggerSource = triggerSource,
            hasMicPermission = hasMicPermission,
            isPasswordField = activeField?.isPassword == true,
            onMissingPermission = {
                val intent = Intent(this, PermissionTrampolineActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                startActivity(intent)
            },
        )
    }

    private fun openSettings() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    private fun showKeyboardPicker() {
        voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Ready")
        getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
    }

    private fun renderPipelineState(state: VoiceState) {
        val card = floatingCard ?: return
        val status = statusView ?: return

        when (state) {
            is VoiceState.Idle -> {
                card.background = buildCardBackground(0xFF334155.toInt())
                status.setTextColor(0xFFE2E8F0.toInt())
                status.text = state.statusMessage
                rebuildButtonsIfNeeded("IDLE", idleActions())
            }
            is VoiceState.Recording -> {
                val borderColor = if (state.isCapWarning) 0xFFF59E0B.toInt() else 0xFFEF4444.toInt()
                card.background = buildCardBackground(borderColor)
                status.setTextColor(if (state.isCapWarning) 0xFFFCD34D.toInt() else 0xFFFCA5A5.toInt())
                val sec = state.elapsedMs / 1000L
                val capSec = WavEncoder.DEFAULT_SAFETY_CAP_SECONDS
                val warnTag = if (state.isCapWarning) " [CAP SOON]" else ""
                status.text = String.format(
                    Locale.US,
                    "REC %02d:%02d / %02d:%02d  %s%s",
                    sec / 60,
                    sec % 60,
                    capSec / 60,
                    capSec % 60,
                    buildRmsBar(state.liveRms),
                    warnTag,
                )
                rebuildButtonsIfNeeded(
                    "RECORDING",
                    listOf(
                        DeckAction("Stop & Send", accentColor = 0xFF991B1B.toInt()) {
                            voicePipeline.stopRecordingAndTranscribe()
                        },
                        DeckAction("Cancel") {
                            voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Cancelled")
                        },
                        DeckAction("Hide ⌄") {
                            voicePipeline.abortSession(dropRetainedWav = true)
                            requestHideSelf(0)
                        },
                    ),
                )
            }
            is VoiceState.Transcribing -> {
                card.background = buildCardBackground(0xFF0EA5E9.toInt())
                status.setTextColor(0xFF7DD3FC.toInt())
                val label = if (state.isRetry) "Retrying Groq STT" else "Transcribing Groq STT"
                status.text = "$label (${state.durationMs} ms clip)..."
                rebuildButtonsIfNeeded(
                    "TRANSCRIBING",
                    listOf(
                        DeckAction("Cancel") {
                            voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Cancelled")
                        },
                        DeckAction("Hide ⌄") {
                            voicePipeline.abortSession(dropRetainedWav = true)
                            requestHideSelf(0)
                        },
                    ),
                )
            }
            is VoiceState.Polishing -> {
                card.background = buildCardBackground(0xFF8B5CF6.toInt())
                status.setTextColor(0xFFC4B5FD.toInt())
                status.text = "Polishing..."
            }
            is VoiceState.Committed -> {
                card.background = buildCardBackground(0xFF10B981.toInt())
                status.setTextColor(0xFF6EE7B7.toInt())
                status.text = "Committed (${state.latencyMs} ms): \"${state.transcript.take(64)}\""
                rebuildButtonsIfNeeded("IDLE", idleActions())
            }
            is VoiceState.ErrorRetry -> {
                card.background = buildCardBackground(0xFFF59E0B.toInt())
                status.setTextColor(0xFFFDE68A.toInt())
                status.text = "STT Error: ${state.message}"
                // Spec: never pin Switch KB or Hide ⌄ onto the Error strip.
                val actions = buildList {
                    if (state.canOpenSettings) add(DeckAction("Settings") { openSettings() })
                    add(DeckAction("Retry") {
                        voicePipeline.retryLastClip(isPasswordField = activeField?.isPassword == true)
                    })
                    add(DeckAction("Dismiss") { voicePipeline.dismissError() })
                }
                rebuildButtonsIfNeeded(if (state.canOpenSettings) "ERROR_SETTINGS" else "ERROR", actions)
            }
        }
    }

    private fun idleActions(): List<DeckAction> = listOf(
        DeckAction("Mic (Tap)") { triggerVoiceToggle("On-Screen Mic") },
        DeckAction("Test Commit") {
            voicePipeline.abortSession(dropRetainedWav = true, statusMessage = "Committed zero-composition text")
            currentInputConnection?.commitText("DraftDeck OK ", 1)
        },
        DeckAction("Switch KB") { showKeyboardPicker() },
        DeckAction("Settings") { openSettings() },
        DeckAction("Hide ⌄") {
            voicePipeline.abortSession(dropRetainedWav = true)
            requestHideSelf(0)
        },
    )

    private fun renderDiagnostics(diag: VoiceDiagnostics) {
        val view = telemetryView ?: return
        val floorTag = when {
            diag.evaluatedWindowCount > 0 -> {
                if (diag.activeWindowCount >= WavEncoder.MIN_ACTIVE_SPEECH_WINDOWS) "PASS" else "SILENCE"
            }
            diag.totalSamples == 0L -> "n/a"
            diag.peakWindowRms >= WavEncoder.DEAD_SILENCE_RMS_FLOOR -> "LIVE"
            else -> "BELOW_FLOOR"
        }
        view.text = buildString {
            appendLine("Device: ${diag.routedDevice} | Src: ${diag.audioSource}")
            appendLine("Samples: ${diag.nonZeroSamples}/${diag.totalSamples} non-zero | Clip: ${diag.durationMs} ms")
            appendLine(
                String.format(
                    Locale.US,
                    "RMS(20ms): live=%.4f peak=%.4f mean=%.4f active=%d/%d [>=%.3f: %s]",
                    diag.liveWindowRms,
                    diag.peakWindowRms,
                    diag.meanWindowRms,
                    diag.activeWindowCount,
                    diag.evaluatedWindowCount,
                    WavEncoder.DEAD_SILENCE_RMS_FLOOR,
                    floorTag,
                ),
            )
            appendLine("Trigger: ${diag.lastTriggerSource} | Key: ${diag.lastCapturedKey}")
            append("Groq Key: $keyStatusLabel | Init: ${diag.audioInitNote}")
        }
    }

    private fun rebuildButtonsIfNeeded(signature: String, actions: List<DeckAction>) {
        if (signature == currentRowSignature && actionButtons.size == actions.size) return
        val row = buttonRow ?: return
        currentRowSignature = signature
        row.removeAllViews()
        actionButtons.clear()

        actions.forEachIndexed { index, action ->
            val btn = TextView(this).apply {
                text = action.label
                tag = action.accentColor
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, 16f)
                setPadding(16, 12, 16, 12)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { if (index > 0) leftMargin = 10 }
                setOnClickListener {
                    virtualFocusIndex = index
                    renderVirtualFocus()
                    action.onClick()
                }
            }
            actionButtons.add(btn)
            row.addView(btn)
        }
        virtualFocusIndex = 0
        renderVirtualFocus()
    }

    private fun renderVirtualFocus() {
        actionButtons.forEachIndexed { idx, view ->
            val focused = idx == virtualFocusIndex
            val baseColor = (view.tag as? Int) ?: 0xFF1E293B.toInt()
            view.background = GradientDrawable().apply {
                setColor(if (focused) 0xFF0284C7.toInt() else baseColor)
                cornerRadius = 12f
                setStroke(if (focused) 3 else 1, if (focused) 0xFF7DD3FC.toInt() else 0xFF475569.toInt())
            }
        }
    }

    private fun buildCardBackground(strokeColor: Int): GradientDrawable = GradientDrawable().apply {
        setColor(0xEB111827.toInt())
        cornerRadius = 18f
        setStroke(3, strokeColor)
    }

    private fun buildRmsBar(rms: Double): String {
        val level = ((rms / 0.15) * 8.0).toInt().coerceIn(0, 8)
        return "[" + "#".repeat(level) + ".".repeat(8 - level) + "]"
    }

    private fun registerVoiceToggleReceiver() {
        if (voiceReceiverRegistered) return
        ContextCompat.registerReceiver(
            this,
            voiceToggleReceiver,
            IntentFilter(ACTION_VOICE_TOGGLE),
            ContextCompat.RECEIVER_EXPORTED,
        )
        voiceReceiverRegistered = true
    }

    private fun unregisterVoiceToggleReceiver() {
        if (!voiceReceiverRegistered) return
        runCatching { unregisterReceiver(voiceToggleReceiver) }
        voiceReceiverRegistered = false
    }

    @Suppress("DEPRECATION")
    private fun applyBackDispositionGuard() {
        setBackDisposition(BACK_DISPOSITION_WILL_NOT_DISMISS)
    }

    private fun isNavKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_BACK -> true
        else -> false
    }

    private fun isPhysicalMicKey(keyCode: Int): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOICE_ASSIST,
        KeyEvent.KEYCODE_ASSIST,
        KeyEvent.KEYCODE_SEARCH -> true
        else -> false
    }

    private fun isPasswordField(info: EditorInfo?): Boolean {
        val inputType = info?.inputType ?: return false
        val klass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        return when (klass) {
            InputType.TYPE_CLASS_TEXT -> variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            else -> false
        }
    }

    companion object {
        const val ACTION_VOICE_TOGGLE = "io.github.zymb26.draftdeck.ACTION_VOICE_TOGGLE"
    }
}
