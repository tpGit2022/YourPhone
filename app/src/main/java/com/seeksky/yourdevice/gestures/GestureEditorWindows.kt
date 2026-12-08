package com.seeksky.yourdevice.gestures

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.withTranslation
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal class GestureEditorWindows(private val context: Context) {
    private val manager = checkNotNull(context.getSystemService(WindowManager::class.java))
    private val dark = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val surface = if (dark) 0xFF263044.toInt() else 0xFFF0F3FA.toInt()
    private val foregroundColor = if (dark) 0xFFE4EAF7.toInt() else 0xFF191E2A.toInt()
    private val accent = if (dark) 0xFFA9C8FF.toInt() else 0xFF385B90.toInt()
    private val onAccent = if (dark) 0xFF18355F.toInt() else Color.WHITE
    private var bar: LinearLayout? = null
    private var barPosition: ScreenPoint? = null
    private var playbackControl: TextView? = null
    private var playbackPosition: ScreenPoint? = null
    private var toolbarOpacity = GestureSettings().toolbarOpacity
    private var panel: LinearLayout? = null
    private val markers = mutableListOf<View>()
    private var guide: View? = null

    fun screen(): GestureScreen = manager.gestureScreen()

    fun setToolbarOpacity(opacity: Int) {
        toolbarOpacity = opacity
        bar?.background?.alpha = toolbarAlpha()
        playbackControl?.background?.alpha = toolbarAlpha()
    }

    fun toolbar(actions: List<Pair<String, () -> Unit>>) {
        hidePlaybackControl()
        remove(bar)
        val wrapper = column().apply {
            background = pill(surface, 20).apply { alpha = toolbarAlpha() }
            elevation = dp(6).toFloat()
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val params = window(dp(96), WRAP).apply {
            setTitle("YourDevice 手势工具栏")
            x = (barPosition?.x ?: dp(10)).coerceIn(0, (screen().width - dp(96)).coerceAtLeast(0))
            y = (barPosition?.y ?: dp(148)).coerceIn(0, (screen().height - dp(360)).coerceAtLeast(0))
        }
        val grip = label("拖动", 13).apply {
            gravity = Gravity.CENTER
            contentDescription = "拖动悬浮工具栏"
        }
        wrapper.addView(grip, LinearLayout.LayoutParams(MATCH, dp(40)))
        actions.forEach { (title, callback) ->
            wrapper.addView(button(title, primary = title == "运行", onToolbar = true, onClick = callback))
        }
        moveOnDrag(grip, wrapper, params) { barPosition = ScreenPoint(params.x, params.y) }
        manager.addView(wrapper, params)
        bar = wrapper
    }

    fun showPlaybackControl(onPause: () -> Unit, onStop: () -> Unit) {
        hidePlaybackControl()
        val display = screen()
        val position = playbackPosition ?: barPosition ?: ScreenPoint(dp(10), dp(148))
        val params = window(dp(100), dp(56)).apply {
            setTitle("YourDevice 回放控制")
            x = position.x.coerceIn(0, (display.width - width).coerceAtLeast(0))
            y = position.y.coerceIn(0, (display.height - height).coerceAtLeast(0))
        }
        val view = label("", 13).apply {
            gravity = Gravity.CENTER
            background = pill(surface, 20, accent).apply { alpha = toolbarAlpha() }
            elevation = dp(6).toFloat()
            setOnClickListener { onPause() }
            setOnLongClickListener {
                onStop()
                true
            }
        }
        moveOnDrag(view, view, params, allowLongPress = true) { playbackPosition = ScreenPoint(params.x, params.y) }
        manager.addView(view, params)
        playbackControl = view
        updatePlaybackControl(GestureRunState.RUNNING)
    }

    fun updatePlaybackControl(state: GestureRunState) {
        playbackControl?.apply {
            text = when (state) {
                GestureRunState.RUNNING -> "暂停\n长按停止"
                GestureRunState.PAUSED -> "继续\n长按停止"
                GestureRunState.STOPPED -> "正在停止…"
            }
            contentDescription = text
        }
    }

    /** Move the control away before injecting a touch that would otherwise hit it. */
    fun avoidPlaybackTouch(point: ScreenPoint): Boolean {
        val view = playbackControl ?: return false
        val params = view.layoutParams as WindowManager.LayoutParams
        val origin = IntArray(2).also(view::getLocationOnScreen)
        val margin = dp(4)
        if (point.x !in (origin[0] - margin)..(origin[0] + params.width + margin) ||
            point.y !in (origin[1] - margin)..(origin[1] + params.height + margin)
        ) return false

        val display = screen()
        params.x = if (point.x < display.width / 2) (display.width - params.width - dp(10)).coerceAtLeast(0) else dp(10)
        manager.updateViewLayout(view, params)
        return true
    }

    private fun hidePlaybackControl() {
        remove(playbackControl)
        playbackControl = null
    }

    fun marks(steps: List<GestureStep>, onMove: (Int, Boolean, ScreenPoint) -> Unit, onEdit: (Int) -> Unit) {
        clearMarks()
        val points = steps.toMutableList()
        val markerSize = dp(42)
        val screen = screen()
        if (steps.any { it.action == GestureAction.SWIPE }) {
            val arrows = object : View(context) {
                private val origin = IntArray(2)
                private val endpointRadius = dp(22)
                private val arrowLength = dp(12)
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = accent
                    strokeWidth = dp(3).toFloat()
                    strokeCap = Paint.Cap.ROUND
                }

                override fun onDraw(canvas: Canvas) {
                    getLocationOnScreen(origin)
                    canvas.withTranslation(-origin[0].toFloat(), -origin[1].toFloat()) {
                        for (step in points) {
                            if (step.action != GestureAction.SWIPE) continue
                            val x = step.end.x.toFloat()
                            val y = step.end.y.toFloat()
                            val angle = atan2(y - step.start.y, x - step.start.x)
                            val tipX = x - endpointRadius * cos(angle)
                            val tipY = y - endpointRadius * sin(angle)
                            drawLine(step.start.x.toFloat(), step.start.y.toFloat(), tipX, tipY, paint)
                            for (direction in -1..1 step 2) {
                                val wing = angle + direction * 0.55f
                                drawLine(tipX, tipY, tipX - arrowLength * cos(wing), tipY - arrowLength * sin(wing), paint)
                            }
                        }
                    }
                }
            }
            val params = window(MATCH, MATCH).apply {
                setTitle("YourDevice 滑动连线")
                flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                alpha = 0.55f
            }
            manager.addView(arrows, params)
            guide = arrows
        }

        fun marker(index: Int, end: Boolean, center: ScreenPoint, text: String) {
            val view = label(text, 13).apply {
                gravity = Gravity.CENTER
                contentDescription = "动作 ${index + 1} ${points[index].action.title}" +
                    if (points[index].action == GestureAction.SWIPE) { if (end) "终点" else "起点" } else "标记"
                background = pill(surface, 40, accent)
                setOnClickListener { onEdit(index) }
            }
            val params = window(markerSize, markerSize).apply {
                setTitle("YourDevice 动作 ${index + 1}${if (end) " 终点" else ""}")
                x = center.x.coerceIn(0, screen.width - 1) - markerSize / 2
                y = center.y.coerceIn(0, screen.height - 1) - markerSize / 2
            }
            moveOnDrag(view, view, params, markerSize / 2) { position ->
                val step = points[index]
                points[index] = if (end) step.copy(end = position) else step.copy(start = position)
                onMove(index, end, position)
                guide?.invalidate()
            }
            manager.addView(view, params)
            markers.add(view)
        }

        steps.forEachIndexed { index, step ->
            if (step.action.usesPoint) marker(index, false, step.start, "${index + 1}${if (step.action == GestureAction.SWIPE) "起" else ""}")
            if (step.action == GestureAction.SWIPE) marker(index, true, step.end, "${index + 1}终")
        }

        // The compact toolbar stays above the editable handles even when they overlap it.
        bar?.let { view ->
            val params = view.layoutParams as WindowManager.LayoutParams
            remove(view)
            manager.addView(view, params)
        }
    }

    fun showPanel(title: String, focusable: Boolean = false, content: LinearLayout.() -> Unit) {
        closePanel()
        val wrapper = column().apply {
            background = pill(surface, 26)
            elevation = dp(8).toFloat()
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        wrapper.addView(label(title, 20).apply { setPadding(dp(8), dp(6), dp(8), dp(10)) })
        val body = column().apply(content)
        val cap = (screen().height - dp(150)).coerceIn(dp(140), dp(500))
        val scroll = object : ScrollView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val height = MeasureSpec.getSize(heightMeasureSpec).takeIf { it > 0 } ?: cap
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(minOf(height, cap), MeasureSpec.AT_MOST))
            }
        }.apply { addView(body) }
        wrapper.addView(scroll)
        val params = window(minOf(dp(380), screen().width - dp(24)), WRAP).apply {
            setTitle("YourDevice $title")
            gravity = Gravity.CENTER
            if (focusable) {
                flags = flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            }
        }
        manager.addView(wrapper, params)
        panel = wrapper
    }

    fun closePanel() {
        remove(panel)
        panel = null
    }

    fun clearMarks() {
        markers.forEach(::remove)
        markers.clear()
        remove(guide)
        guide = null
    }

    fun clear() {
        closePanel()
        clearMarks()
        hidePlaybackControl()
        remove(bar)
        bar = null
    }

    fun button(text: String, primary: Boolean = false, onToolbar: Boolean = false, onClick: () -> Unit): TextView = label(text, 14).apply {
        gravity = Gravity.CENTER
        minHeight = dp(48)
        setPadding(dp(6), dp(4), dp(6), dp(4))
        background = if (onToolbar) {
            RippleDrawable(ColorStateList.valueOf(0x33778399), null, pill(Color.WHITE, 16))
        } else {
            pill(if (primary) accent else surface, 16)
        }
        setTextColor(when {
            primary && onToolbar -> accent
            primary -> onAccent
            else -> foregroundColor
        })
        setOnClickListener { onClick() }
    }

    fun edit(value: String, hint: String): EditText = EditText(context).apply {
        setTextColor(foregroundColor)
        setHintTextColor(accent)
        setSingleLine()
        setText(value)
        this.hint = hint
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    fun checkBox(text: String, checked: Boolean): CheckBox = CheckBox(context).apply {
        this.text = text
        isChecked = checked
        setTextColor(foregroundColor)
        buttonTintList = ColorStateList.valueOf(accent)
    }

    fun label(text: String, size: Int = 14): TextView = TextView(context).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(foregroundColor)
    }

    fun row(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    // Overlay positions use physical screen pixels, including in RTL locales.
    @SuppressLint("RtlHardcoded")
    private fun window(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) {
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
    }

    @Suppress("ClickableViewAccessibility")
    private fun moveOnDrag(
        handle: View, window: View, params: WindowManager.LayoutParams, markerRadius: Int = 0,
        allowLongPress: Boolean = false,
        onMove: (ScreenPoint) -> Unit,
    ) {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var x = 0f
        var y = 0f
        var initialX = 0
        var initialY = 0
        var offsetX = 0
        var offsetY = 0
        var moved = false
        var longPressed = false
        val longClick = Runnable {
            if (handle.isAttachedToWindow) {
                longPressed = true
                handle.performLongClick()
            }
        }
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    x = event.rawX
                    y = event.rawY
                    initialX = params.x
                    initialY = params.y
                    val origin = IntArray(2).also(window::getLocationOnScreen)
                    offsetX = origin[0] - initialX
                    offsetY = origin[1] - initialY
                    moved = false
                    longPressed = false
                    if (allowLongPress) view.postDelayed(longClick, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - x
                    val dy = event.rawY - y
                    if (!longPressed && (moved || abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        if (allowLongPress) view.removeCallbacks(longClick)
                        val screen = screen()
                        val maxX = if (markerRadius > 0) screen.width - markerRadius - 1 else (screen.width - window.width).coerceAtLeast(0)
                        val maxY = if (markerRadius > 0) screen.height - markerRadius - 1 else (screen.height - window.height).coerceAtLeast(0)
                        params.x = (initialX + offsetX + dx.roundToInt()).coerceIn(-markerRadius, maxX) - offsetX
                        params.y = (initialY + offsetY + dy.roundToInt()).coerceIn(-markerRadius, maxY) - offsetY
                        manager.updateViewLayout(window, params)
                        onMove(ScreenPoint(params.x + offsetX + markerRadius, params.y + offsetY + markerRadius))
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (allowLongPress) view.removeCallbacks(longClick)
                    if (!moved && !longPressed) view.performClick()
                }
                MotionEvent.ACTION_CANCEL -> if (allowLongPress) view.removeCallbacks(longClick)
            }
            true
        }
    }

    private fun remove(view: View?) {
        if (view != null) manager.removeViewImmediate(view)
    }

    private fun pill(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(2), it) }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private fun toolbarAlpha() = (255 * toolbarOpacity / 100f).roundToInt()

    private companion object {
        const val MATCH = WindowManager.LayoutParams.MATCH_PARENT
        const val WRAP = WindowManager.LayoutParams.WRAP_CONTENT
    }
}
