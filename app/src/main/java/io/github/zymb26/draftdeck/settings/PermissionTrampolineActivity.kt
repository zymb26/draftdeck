package io.github.zymb26.draftdeck.settings

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class PermissionTrampolineActivity : ComponentActivity() {

    private var cardShown = false

    private val requestMicLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            finish()
        } else {
            showFallbackCard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (hasMicPermission()) {
            finish()
            return
        }
        if (savedInstanceState == null) {
            requestMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            showFallbackCard()
        }
    }

    override fun onResume() {
        super.onResume()
        if (hasMicPermission()) {
            finish()
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

    private fun showFallbackCard() {
        if (cardShown) return
        cardShown = true

        val root = FrameLayout(this).apply {
            setBackgroundColor(0x99000000.toInt())
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 32, 36, 32)
            background = GradientDrawable().apply {
                setColor(0xFF111827.toInt())
                cornerRadius = 20f
                setStroke(2, 0xFF334155.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(
                640,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
        }

        val title = TextView(this).apply {
            text = "Microphone Access Needed"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        }

        val body = TextView(this).apply {
            text = "DraftDeck captures audio directly for your BYOK STT provider (no Google Assistant dependency). Allow Microphone access below or in System App Permissions."
            setTextColor(0xFFCBD5E1.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, 12, 0, 24)
        }

        val tryAgainBtn = createActionButton("Try Again") {
            requestMicLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        val sysSettingsBtn = createActionButton("Open System App Permissions") {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            )
            startActivity(intent)
        }
        val cancelBtn = createActionButton("Cancel") {
            finish()
        }

        card.addView(title)
        card.addView(body)
        card.addView(tryAgainBtn)
        card.addView(sysSettingsBtn)
        card.addView(cancelBtn)
        root.addView(card)

        setContentView(root)
        tryAgainBtn.requestFocus()
    }

    private fun createActionButton(label: String, onClick: () -> Unit): TextView {
        val focused = GradientDrawable().apply {
            setColor(0xFF0284C7.toInt())
            cornerRadius = 12f
            setStroke(3, 0xFF7DD3FC.toInt())
        }
        val normal = GradientDrawable().apply {
            setColor(0xFF1E293B.toInt())
            cornerRadius = 12f
            setStroke(1, 0xFF475569.toInt())
        }
        val bg = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), normal)
        }

        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            isFocusable = true
            isClickable = true
            setPadding(24, 16, 24, 16)
            background = bg
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = 12
            }
            setOnClickListener { onClick() }
        }
    }
}
