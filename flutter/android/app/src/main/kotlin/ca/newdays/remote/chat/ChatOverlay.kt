// NEWDAYS: native in-session chat window for the pos flavor (spec PHASE5 s14.5, fallback A).
//
// Why native: upstream's controlled-side chat is a Flutter OverlayEntry inside RustDesk's own activity
// (flutter/lib/models/chat_model.dart showChatIconOverlay/showChatWindowOverlay), fed by the "chat_server_mode"
// event, which reaches Dart only while that activity's Flutter engine runs. With the POS app in front the merchant
// never sees it. This window is a TYPE_APPLICATION_OVERLAY view owned by MainService: it floats over the POS without
// hiding it. It needs "display over other apps", granted by the SUNMI profile (Alert Window); without it the window
// is not shown and nothing is requested (s14.2 P6).
//
// Focus: the window is not focusable (key events, e.g. a barcode scanner, keep going to the POS) until the merchant
// taps the text field; a touch outside the window makes it non-focusable again.
// The message text is never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.chat

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ca.newdays.remote.NewdaysColors
import ca.newdays.remote.PosPolicy

class ChatOverlay(context: Context, private val onSend: (String) -> Unit) {
    private val ctx = context.applicationContext
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var list: LinearLayout? = null
    private var scroll: ScrollView? = null
    private var input: EditText? = null

    val isShown: Boolean get() = root != null

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    /** Show the window (if allowed) and render [messages]. */
    fun show(messages: List<ChatState.Message>) {
        if (root == null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(ctx)) {
                Log.w(TAG, "display over other apps not granted: chat window not shown (never requested)")
                return
            }
            try {
                create()
            } catch (e: RuntimeException) {
                // WindowManager.BadTokenException / SecurityException: no window, no prompt.
                Log.w(TAG, "chat window could not be added: ${e.javaClass.simpleName}")
                root = null
                return
            }
        }
        render(messages)
    }

    /** Re-render the list if the window is shown. */
    fun update(messages: List<ChatState.Message>) {
        if (root != null) render(messages)
    }

    fun hide() {
        val view = root ?: return
        hideKeyboard()
        try {
            wm.removeView(view)
        } catch (e: RuntimeException) {
            Log.w(TAG, "chat window remove failed: ${e.javaClass.simpleName}")
        }
        root = null
        params = null
        list = null
        scroll = null
        input = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun create() {
        @Suppress("DEPRECATION")
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val lp = WindowManager.LayoutParams(
            dp(WIDTH_DP), dp(HEIGHT_DP), type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(24)
            y = dp(24)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            title = PosPolicy.APP_NAME
        }

        val panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(NewdaysColors.PAPER, 16).apply { setStroke(dp(1), NewdaysColors.SUN_DEEP) }
            clipToOutline = true
            elevation = dp(8).toFloat()
        }

        // Header: ink band with the app name; drag it to move the window; X hides it until the next message.
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(NewdaysColors.INK)
            setPadding(dp(16), dp(10), dp(8), dp(10))
        }
        header.addView(TextView(ctx).apply {
            text = PosPolicy.APP_NAME
            setTextColor(NewdaysColors.PAPER)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(ctx).apply {
            text = "✕"
            contentDescription = "Close"
            setTextColor(NewdaysColors.PAPER)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { hide() }
        })
        header.setOnTouchListener(DragListener())
        panel.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val messages = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val scrollView = ScrollView(ctx).apply {
            isFillViewport = true
            addView(messages, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        panel.addView(scrollView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(NewdaysColors.DAWN_TOP)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val field = EditText(ctx).apply {
            hint = "Type a reply"
            setHintTextColor(NewdaysColors.INK_SOFT)
            setTextColor(NewdaysColors.INK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            background = rounded(NewdaysColors.PAPER, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = 3
            setOnTouchListener { v, e ->
                if (e.action == MotionEvent.ACTION_DOWN) setWindowFocusable(true, v)
                false
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { send(); true } else false
            }
        }
        row.addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sendButton = Button(ctx).apply {
            text = "Send"
            isAllCaps = false
            setTextColor(NewdaysColors.INK)
            typeface = Typeface.DEFAULT_BOLD
            background = rounded(NewdaysColors.SUN, 10)
            minHeight = dp(44)
            setOnClickListener { send() }
            setOnTouchListener { v, e ->
                // sun-deep while pressed (s14.3 primary button).
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> v.background = rounded(NewdaysColors.SUN_DEEP, 10)
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> v.background = rounded(NewdaysColors.SUN, 10)
                }
                false
            }
        }
        row.addView(sendButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        panel.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // A touch outside the window gives key focus back to the POS.
        panel.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_OUTSIDE) setWindowFocusable(false, null)
            false
        }

        wm.addView(panel, lp)
        root = panel
        params = lp
        list = messages
        scroll = scrollView
        input = field
    }

    private fun send() {
        val field = input ?: return
        val text = field.text?.toString().orEmpty()
        if (text.isBlank()) return
        field.setText("")
        onSend(text)
    }

    private fun setWindowFocusable(focusable: Boolean, focusView: View?) {
        val view = root ?: return
        val lp = params ?: return
        val notFocusable = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val want = if (focusable) lp.flags and notFocusable.inv() else lp.flags or notFocusable
        if (want != lp.flags) {
            lp.flags = want
            try {
                wm.updateViewLayout(view, lp)
            } catch (e: RuntimeException) {
                Log.w(TAG, "chat window update failed: ${e.javaClass.simpleName}")
            }
        }
        if (focusable && focusView != null) {
            focusView.requestFocus()
            focusView.post {
                (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(focusView, InputMethodManager.SHOW_IMPLICIT)
            }
        } else if (!focusable) {
            hideKeyboard()
        }
    }

    private fun hideKeyboard() {
        val field = input ?: return
        (ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(field.windowToken, 0)
    }

    private fun render(messages: List<ChatState.Message>) {
        val container = list ?: return
        container.removeAllViews()
        for (m in messages) {
            val bubble = TextView(ctx).apply {
                text = m.text
                setTextColor(NewdaysColors.INK)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(dp(12), dp(8), dp(12), dp(8))
                // Supporter on dawn-top, merchant on sun (s14.5).
                background = rounded(if (m.fromSupporter) NewdaysColors.DAWN_TOP else NewdaysColors.SUN, 12)
                setTextIsSelectable(false)
            }
            container.addView(bubble, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(6)
                gravity = if (m.fromSupporter) Gravity.START else Gravity.END
                if (m.fromSupporter) marginEnd = dp(40) else marginStart = dp(40)
            })
        }
        scroll?.post { scroll?.fullScroll(View.FOCUS_DOWN) }
    }

    private inner class DragListener : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val lp = params ?: return false
            val view = root ?: return false
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    // Gravity END: x grows to the left.
                    lp.x = (startX - (e.rawX - downX)).toInt().coerceAtLeast(0)
                    lp.y = (startY + (e.rawY - downY)).toInt().coerceAtLeast(0)
                    try {
                        wm.updateViewLayout(view, lp)
                    } catch (ex: RuntimeException) {
                        Log.w(TAG, "chat window move failed: ${ex.javaClass.simpleName}")
                    }
                    return true
                }
            }
            return false
        }
    }

    companion object {
        private const val TAG = "NewdaysChat"
        private const val WIDTH_DP = 340
        private const val HEIGHT_DP = 420
    }
}
