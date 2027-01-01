package io.github.zymb26.draftdeck.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.content.ContextCompat
import io.github.zymb26.draftdeck.BuildConfig

class SettingsActivity : ComponentActivity() {

    private lateinit var imeStatusView: TextView
    private lateinit var micStatusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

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
            setPadding(0, 6, 0, 20)
        }

        val byokNote = TextView(this).apply {
            text = "100% independent BYOK voice & AI cleanup stack — raw audio stays in volatile RAM with zero Google Assistant or system speech-recognizer dependency."
            setTextColor(0xFFCBD5E1.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, 0, 0, 24)
        }

        imeStatusView = TextView(this).apply {
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, 8)
        }

        micStatusView = TextView(this).apply {
            setTextColor(0xFFE2E8F0.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, 0, 0, 24)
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

        root.addView(header)
        root.addView(meta)
        root.addView(byokNote)
        root.addView(imeStatusView)
        root.addView(micStatusView)
        root.addView(openImeSettingsBtn)
        root.addView(showPickerBtn)
        root.addView(requestMicBtn)
        root.addView(appPermsBtn)

        scroll.addView(root)
        setContentView(scroll)
        openImeSettingsBtn.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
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

    private fun createFocusableButton(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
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
            ).apply {
                bottomMargin = 14
            }
            setOnClickListener { onClick() }
        }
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
