package io.github.zymb26.draftdeck.ime

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import io.github.zymb26.draftdeck.BuildConfig
import io.github.zymb26.draftdeck.settings.PermissionTrampolineActivity

class TvKeyboardService : InputMethodService() {

    private data class FieldSignature(
        val packageName: String?,
        val fieldId: Int,
        val isPassword: Boolean,
    )

    private var rootContainer: FrameLayout? = null
    private var floatingCard: LinearLayout? = null
    private var statusView: TextView? = null
    private val actionButtons = mutableListOf<TextView>()
    private val touchRect = Rect()
    private var virtualFocusIndex = 0
    private var activeField: FieldSignature? = null

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean = true

    override fun onCreateInputView(): View {
        actionButtons.clear()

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
            background = GradientDrawable().apply {
                setColor(0xE6111827.toInt())
                cornerRadius = 18f
                setStroke(2, 0xFF334155.toInt())
            }
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply {
                bottomMargin = 32
            }
        }

        val title = TextView(this).apply {
            text = "DraftDeck Keyboard (${BuildConfig.VERSION_NAME})"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
        }

        val status = TextView(this).apply {
            text = "Skeleton active • True Pass-Through • Back swallowed"
            setTextColor(0xFF94A3B8.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 16f)
            setPadding(0, 4, 0, 14)
        }
        statusView = status

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val commitBtn = createDeckButton("Test Commit", 0) {
            currentInputConnection?.commitText("DraftDeck OK ", 1)
            statusView?.text = "Committed zero-composition text"
        }
        val micBtn = createDeckButton("Mic Permission", 1) {
            handleMicAction()
        }
        val hideBtn = createDeckButton("Hide ⌄", 2) {
            requestHideSelf(0)
        }

        listOf(commitBtn, micBtn, hideBtn).forEach { btn ->
            actionButtons.add(btn)
            row.addView(btn)
        }

        card.addView(title)
        card.addView(status)
        card.addView(row)
        root.addView(card)

        rootContainer = root
        floatingCard = card
        virtualFocusIndex = 0
        renderVirtualFocus()

        return root
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        val isPassword = isPasswordField(attribute)
        val nextField = FieldSignature(
            packageName = attribute?.packageName,
            fieldId = attribute?.fieldId ?: 0,
            isPassword = isPassword,
        )
        val realFieldSwitch = !restarting || nextField != activeField
        activeField = nextField

        if (isPassword) {
            statusView?.text = "Voice disabled in password fields"
        } else if (realFieldSwitch) {
            statusView?.text = "Ready • ${attribute?.packageName ?: "unknown app"}"
        }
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
            touchRect.set(0, 0, card.width, card.height)
            root.offsetDescendantRectToMyCoords(card, touchRect)
            outInsets.touchableRegion.set(touchRect)
        } else {
            outInsets.touchableRegion.setEmpty()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (!isInputViewShown || actionButtons.isEmpty()) {
            return super.onKeyDown(keyCode, event)
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_BACK -> true
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                virtualFocusIndex = (virtualFocusIndex - 1 + actionButtons.size) % actionButtons.size
                renderVirtualFocus()
                true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                virtualFocusIndex = (virtualFocusIndex + 1) % actionButtons.size
                renderVirtualFocus()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> true
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                actionButtons[virtualFocusIndex].performClick()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (!isInputViewShown) {
            return super.onKeyUp(keyCode, event)
        }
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

    private fun handleMicAction() {
        if (activeField?.isPassword == true) {
            statusView?.text = "Voice disabled in password fields"
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {
            statusView?.text = "RECORD_AUDIO granted (Phase 04 audio spike next)"
        } else {
            val intent = Intent(this, PermissionTrampolineActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
            }
            startActivity(intent)
        }
    }

    private fun createDeckButton(label: String, index: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
            setPadding(22, 12, 22, 12)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                if (index > 0) leftMargin = 12
            }
            setOnClickListener {
                virtualFocusIndex = index
                renderVirtualFocus()
                onClick()
            }
        }
    }

    private fun renderVirtualFocus() {
        actionButtons.forEachIndexed { idx, view ->
            val focused = idx == virtualFocusIndex
            view.background = GradientDrawable().apply {
                setColor(if (focused) 0xFF0284C7.toInt() else 0xFF1E293B.toInt())
                cornerRadius = 12f
                setStroke(if (focused) 3 else 1, if (focused) 0xFF7DD3FC.toInt() else 0xFF475569.toInt())
            }
        }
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
}
