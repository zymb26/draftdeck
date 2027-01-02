package io.github.zymb26.draftdeck.settings

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import io.github.zymb26.draftdeck.BuildConfig
import io.github.zymb26.draftdeck.DraftDeckApplication
import io.github.zymb26.draftdeck.data.SpikeKeyStore
import io.github.zymb26.draftdeck.ime.TvKeyboardService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class SettingsActivity : ComponentActivity() {

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var imeStatusView: TextView
    private lateinit var micStatusView: TextView
    private lateinit var apiKeyStatusView: TextView
    private lateinit var apiKeyFeedbackView: TextView
    private lateinit var apiKeyInput: EditText
    private lateinit var pasteClipboardBtn: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)

        val keyStore = (application as DraftDeckApplication).spikeKeyStore

        val scroll = ScrollView(this).apply {
            setBackgroundColor(0xFF0F141A.toInt())
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 48, 64, 48)
        }

        val header = TextView(this).apply {
            text = "DraftDeck Keyboard"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        }

        val meta = TextView(this).apply {
            text = "Version ${BuildConfig.VERSION_NAME} (code ${BuildConfig.VERSION_CODE}) • ABIs: ${Build.SUPPORTED_ABIS.joinToString()}"
            setTextColor(0xFF94A3B8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, 6, 0, 18)
        }

        val byokNote = TextView(this).apply {
            text = "100% independent BYOK voice & AI cleanup stack — raw audio stays in volatile RAM with zero Google Assistant or system speech-recognizer dependency."
            setTextColor(0xFFCBD5E1.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, 0, 0, 20)
        }

        imeStatusView = TextView(this).apply {
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, 6)
        }

        micStatusView = TextView(this).apply {
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, 6)
        }

        apiKeyStatusView = TextView(this).apply {
            text = "Groq API Key: checking..."
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, 20)
        }

        val keySectionHeader = TextView(this).apply {
            text = "Groq STT API Key (Temporary Phase 04 Storage — Tink Vault in Phase 06)"
            setTextColor(0xFF7DD3FC.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, 10)
        }

        apiKeyInput = EditText(this).apply {
            hint = "Enter or paste Groq API key (gsk_...)"
            setHintTextColor(0xFF64748B.toInt())
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(24, 16, 24, 16)
            background = createFocusBg()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 12 }
        }

        val keyButtonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 10 }
        }

        val saveKeyBtn = createRowButton("Save Entered Key", addLeftMargin = false) {
            val entered = apiKeyInput.text?.toString()?.trim().orEmpty()
            if (entered.isEmpty()) {
                apiKeyFeedbackView.text = "Input box is empty — paste or type a key first."
            } else {
                activityScope.launch {
                    keyStore.setGroqApiKey(entered)
                    apiKeyInput.setText("")
                    apiKeyFeedbackView.text = "Saved Groq API key (${SpikeKeyStore.maskKey(entered)})."
                }
            }
        }

        pasteClipboardBtn = createRowButton("Paste from Clipboard", addLeftMargin = true) {
            val clipboard = getSystemService(ClipboardManager::class.java)
            val clipText = clipboard?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(this)
                ?.toString()
                ?.trim()
                .orEmpty()

            if (clipText.isEmpty()) {
                apiKeyFeedbackView.text = "Clipboard is empty."
            } else {
                activityScope.launch {
                    keyStore.setGroqApiKey(clipText)
                    apiKeyInput.setText("")
                    apiKeyFeedbackView.text = "Saved key from clipboard (${SpikeKeyStore.maskKey(clipText)})."
                }
            }
        }

        val clearKeyBtn = createRowButton("Clear", addLeftMargin = true) {
            activityScope.launch {
                keyStore.clearGroqApiKey()
                apiKeyInput.setText("")
                apiKeyFeedbackView.text = "Cleared stored Groq API key."
            }
        }

        keyButtonRow.addView(saveKeyBtn)
        keyButtonRow.addView(pasteClipboardBtn)
        keyButtonRow.addView(clearKeyBtn)

        apiKeyFeedbackView = TextView(this).apply {
            text = "Key is never logged. Copy your key to TV clipboard and click Paste from Clipboard."
            setTextColor(0xFF94A3B8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, 22)
        }

        val openImeSettingsBtn = createFocusableButton("Open Keyboard Settings") {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        val showPickerBtn = createFocusableButton("Show Keyboard Picker") {
            getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
        }
        val requestMicBtn = createFocusableButton("Request Microphone Permission") {
            startActivity(Intent(this, PermissionTrampolineActivity::class.java))
        }
        val appPermsBtn = createFocusableButton("Open System App Permissions") {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
            startActivity(intent)
        }

        val contingencyNote = TextView(this).apply {
            text = "Phase 04 tvQuickActions Contingency Triggers (active only when IME is visible & non-password):\n" +
                "• Broadcast Action: ${TvKeyboardService.ACTION_VOICE_TOGGLE}\n" +
                "• KeyEvent Fallback: KEYCODE_F9"
            setTextColor(0xFF94A3B8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 12, 0, 0)
        }

        root.addView(header)
        root.addView(meta)
        root.addView(byokNote)
        root.addView(imeStatusView)
        root.addView(micStatusView)
        root.addView(apiKeyStatusView)
        root.addView(keySectionHeader)
        root.addView(apiKeyInput)
        root.addView(keyButtonRow)
        root.addView(apiKeyFeedbackView)
        root.addView(openImeSettingsBtn)
        root.addView(showPickerBtn)
        root.addView(requestMicBtn)
        root.addView(appPermsBtn)
        root.addView(contingencyNote)

        scroll.addView(root)
        setContentView(scroll)

        activityScope.launch {
            keyStore.groqApiKeyFlow.collect { key ->
                apiKeyStatusView.text = "Groq API Key: ${SpikeKeyStore.maskKey(key)}"
            }
        }

        pasteClipboardBtn.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
        if (currentFocus == null || currentFocus === apiKeyInput) {
            apiKeyInput.clearFocus()
            pasteClipboardBtn.requestFocus()
        }
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }

    private fun refreshStatuses() {
        val imm = getSystemService(InputMethodManager::class.java)
        val imeEnabled = imm?.enabledInputMethodList?.any { it.packageName == packageName } == true
        val micGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        imeStatusView.text = "IME Enabled: ${if (imeEnabled) "YES" else "NO (enable in Keyboard Settings)"}"
        micStatusView.text = "Microphone (RECORD_AUDIO): ${if (micGranted) "GRANTED" else "NOT GRANTED"}"
    }

    private fun createRowButton(label: String, addLeftMargin: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            setPadding(22, 16, 22, 16)
            background = createFocusBg()
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (addLeftMargin) leftMargin = 12
            }
            setOnClickListener { onClick() }
        }

    private fun createFocusableButton(label: String, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            setPadding(28, 18, 28, 18)
            background = createFocusBg()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = 14 }
            setOnClickListener { onClick() }
        }

    private fun createFocusBg(): StateListDrawable {
        val focused = GradientDrawable().apply {
            setColor(0xFF0284C7.toInt())
            cornerRadius = 14f
            setStroke(3, 0xFF7DD3FC.toInt())
        }
        val normal = GradientDrawable().apply {
            setColor(0xFF1E293B.toInt())
            cornerRadius = 14f
            setStroke(1, 0xFF334155.toInt())
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }
    }
}
