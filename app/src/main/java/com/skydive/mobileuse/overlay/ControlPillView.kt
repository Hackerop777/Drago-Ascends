package com.skydive.mobileuse.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.skydive.mobileuse.R

/**
 * Window 2: Collapsible, edge-docked floating control hosted under TYPE_ACCESSIBILITY_OVERLAY
 * with FLAG_NOT_FOCUSABLE so the soft keyboard and Back navigation remain unaffected.
 *
 * - COLLAPSED: Ultra-slim translucent side handle flush against LEFT or RIGHT screen edge,
 *   showing a colored status strip so Vision models and synthesized taps have near-zero occlusion.
 *   Tap to expand · swipe inward to expand · drag vertically to reposition · drag across center to
 *   switch edges · long-press for instant emergency STOP.
 * - EXPANDED: Full control bar with status dot/label, Mic, Text Command, STOP, and collapse chevron.
 */
class ControlPillView(
    context: Context,
    private val onMicClick: () -> Unit,
    private val onMicLongClick: () -> Unit,
    private val onTextCommandClick: () -> Unit,
    private val onStopClick: () -> Unit,
    private val onExpandClick: () -> Unit,
    private val onCollapseClick: () -> Unit,
    private val onHandleLongPressStop: () -> Unit,
    private val onUserInteraction: () -> Unit,
    private val onDragStart: (rawX: Float, rawY: Float) -> Unit,
    private val onDragMove: (dx: Float, dy: Float, rawX: Float, rawY: Float) -> Unit,
    private val onDragEnd: (dx: Float, dy: Float, rawX: Float, rawY: Float, fromExpanded: Boolean) -> Unit,
) : FrameLayout(context) {

    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var currentState: OverlayVisualState = OverlayVisualState.IDLE
    private var currentMicMuted: Boolean = false
    private var currentDockEdge: DockEdge = DockEdge.RIGHT
    private var currentDockMode: PillDockMode = PillDockMode.COLLAPSED

    private var downRawX = 0f
    private var downRawY = 0f
    private var isDragging = false
    private var longPressTriggered = false
    private var activeTouchFromExpanded = false

    private val handleLongPressRunnable = Runnable {
        if (!isDragging && currentDockMode == PillDockMode.COLLAPSED) {
            longPressTriggered = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onHandleLongPressStop()
        }
    }

    private val edgeHandleView: FrameLayout
    private val handleStatusBar: View
    private val expandedBarView: LinearLayout
    private val statusDot: View
    private val stateLabel: TextView
    private val micButton: ImageButton
    private val textCommandButton: ImageButton
    private val stopButton: TextView
    private val collapseButton: TextView
    private var pulseAnimator: ValueAnimator? = null

    init {
        clipChildren = false
        clipToPadding = false
        elevation = 10f * density

        // --- Collapsed slim edge handle ---
        handleStatusBar = View(context).apply {
            layoutParams = LayoutParams(dp(4), dp(28), Gravity.CENTER)
        }
        edgeHandleView = FrameLayout(context).apply {
            layoutParams = LayoutParams(dp(HANDLE_WIDTH_DP), dp(HANDLE_HEIGHT_DP))
            isClickable = true
            isFocusable = false
            addView(handleStatusBar)
            setOnTouchListener { _, ev -> handleCollapsedTouch(ev) }
        }
        addView(edgeHandleView)

        // --- Expanded control pill ---
        expandedBarView = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(6), dp(4))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        }

        statusDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), dp(10)).apply {
                marginEnd = dp(5)
            }
        }

        stateLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            letterSpacing = 0.04f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginEnd = dp(6)
            }
        }

        micButton = createIconButton(
            iconRes = R.drawable.ic_mic_on,
            description = "Tap to speak or steer; long-press to mute microphone",
        ) {
            onUserInteraction()
            onMicClick()
        }.apply {
            isLongClickable = true
            setOnLongClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onUserInteraction()
                onMicLongClick()
                true
            }
        }

        textCommandButton = createIconButton(
            iconRes = R.drawable.ic_text_command,
            description = "Open text command sheet",
        ) {
            onUserInteraction()
            onTextCommandClick()
        }

        stopButton = TextView(context).apply {
            text = "STOP"
            contentDescription = "Stop agent and clear overlays"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minHeight = dp(34)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.parseColor("#D93025"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(4)
            }
            setOnClickListener {
                onUserInteraction()
                onStopClick()
            }
        }

        collapseButton = TextView(context).apply {
            text = "›"
            contentDescription = "Tuck floating controls to screen edge"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.argb(215, 226, 232, 240))
            gravity = Gravity.CENTER
            minWidth = dp(26)
            minHeight = dp(34)
            setPadding(dp(6), dp(0), dp(6), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener { onCollapseClick() }
        }

        addView(expandedBarView)
        applyDockChrome()
        renderState(OverlayVisualState.IDLE, micMuted = false)
    }

    fun getDockEdge(): DockEdge = currentDockEdge

    fun getDockMode(): PillDockMode = currentDockMode

    fun setDockState(edge: DockEdge, mode: PillDockMode) {
        val changed = currentDockEdge != edge || currentDockMode != mode
        currentDockEdge = edge
        currentDockMode = mode
        cancelHandleLongPress()
        isDragging = false
        applyDockChrome()
        renderState(currentState, currentMicMuted)
        if (changed) {
            requestLayout()
            invalidate()
        }
        post { updateSystemGestureExclusion() }
    }

    fun renderState(state: OverlayVisualState, micMuted: Boolean) {
        currentState = state
        currentMicMuted = micMuted

        // Collapsed handle styling.
        handleStatusBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(state.colorArgb)
        }
        edgeHandleView.background = buildEdgeBackground(
            fillColor = Color.argb(182, 18, 24, 34),
            strokeColor = if (micMuted) {
                Color.argb(175, 251, 191, 36)
            } else {
                Color.argb(95, 255, 255, 255)
            },
            inwardRadiusPx = 12f * density,
            edgeRadiusPx = 0f,
        )
        edgeHandleView.contentDescription =
            "Expand Skydive controls (${state.shortLabel}${if (micMuted) ", mic muted" else ""}). Long-press to stop."

        // Expanded pill styling.
        statusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(state.colorArgb)
        }
        stateLabel.text = state.shortLabel

        val isListeningHot = !micMuted && state == OverlayVisualState.LISTENING
        micButton.setImageResource(if (micMuted) R.drawable.ic_mic_off else R.drawable.ic_mic_on)
        micButton.imageTintList = ColorStateList.valueOf(
            when {
                micMuted -> Color.parseColor("#FBBF24")
                isListeningHot -> Color.parseColor("#38BDF8")
                else -> Color.WHITE
            },
        )
        micButton.contentDescription = if (micMuted) {
            "Mic muted. Tap to speak or steer; long-press to unmute"
        } else {
            "Tap to speak or steer; long-press to mute microphone"
        }
        micButton.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(
                when {
                    micMuted -> Color.argb(65, 251, 191, 36)
                    isListeningHot -> Color.argb(95, 56, 189, 248)
                    else -> Color.argb(30, 255, 255, 255)
                },
            )
        }
        val isActive = state == OverlayVisualState.LISTENING ||
            state == OverlayVisualState.THINKING ||
            state == OverlayVisualState.ACTING ||
            state == OverlayVisualState.PAUSED
        stopButton.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(if (isActive) Color.parseColor("#D93025") else Color.argb(170, 127, 41, 37))
        }
        stopButton.text = if (isActive) "STOP" else "■"
        stopButton.setPadding(if (isActive) dp(11) else dp(9), dp(6), if (isActive) dp(11) else dp(9), dp(6))
        updateStatusPulse(
            shouldPulse = state == OverlayVisualState.LISTENING ||
                state == OverlayVisualState.THINKING ||
                state == OverlayVisualState.ACTING,
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateSystemGestureExclusion()
    }

    override fun onDetachedFromWindow() {
        cancelHandleLongPress()
        pulseAnimator?.cancel()
        pulseAnimator = null
        statusDot.alpha = 1f
        handleStatusBar.alpha = 1f
        super.onDetachedFromWindow()
    }

    private fun applyDockChrome() {
        val isCollapsed = currentDockMode == PillDockMode.COLLAPSED
        edgeHandleView.visibility = if (isCollapsed) VISIBLE else GONE
        expandedBarView.visibility = if (isCollapsed) GONE else VISIBLE

        expandedBarView.background = buildEdgeBackground(
            fillColor = Color.argb(240, 15, 20, 28),
            strokeColor = Color.argb(88, 255, 255, 255),
            inwardRadiusPx = 24f * density,
            edgeRadiusPx = 4f * density,
        )

        expandedBarView.removeAllViews()
        if (currentDockEdge == DockEdge.RIGHT) {
            collapseButton.text = "›"
            (collapseButton.layoutParams as LinearLayout.LayoutParams).apply {
                marginStart = dp(3)
                marginEnd = 0
            }
            expandedBarView.setPadding(dp(10), dp(4), dp(4), dp(4))
            expandedBarView.addView(statusDot)
            expandedBarView.addView(stateLabel)
            expandedBarView.addView(micButton)
            expandedBarView.addView(textCommandButton)
            expandedBarView.addView(stopButton)
            expandedBarView.addView(collapseButton)
        } else {
            collapseButton.text = "‹"
            (collapseButton.layoutParams as LinearLayout.LayoutParams).apply {
                marginStart = 0
                marginEnd = dp(3)
            }
            expandedBarView.setPadding(dp(4), dp(4), dp(10), dp(4))
            expandedBarView.addView(collapseButton)
            expandedBarView.addView(statusDot)
            expandedBarView.addView(stateLabel)
            expandedBarView.addView(micButton)
            expandedBarView.addView(textCommandButton)
            expandedBarView.addView(stopButton)
        }
    }

    private fun buildEdgeBackground(
        fillColor: Int,
        strokeColor: Int,
        inwardRadiusPx: Float,
        edgeRadiusPx: Float,
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadii = when (currentDockEdge) {
            DockEdge.RIGHT -> floatArrayOf(
                inwardRadiusPx, inwardRadiusPx,
                edgeRadiusPx, edgeRadiusPx,
                edgeRadiusPx, edgeRadiusPx,
                inwardRadiusPx, inwardRadiusPx,
            )
            DockEdge.LEFT -> floatArrayOf(
                edgeRadiusPx, edgeRadiusPx,
                inwardRadiusPx, inwardRadiusPx,
                inwardRadiusPx, inwardRadiusPx,
                edgeRadiusPx, edgeRadiusPx,
            )
        }
        setColor(fillColor)
        setStroke(dp(1), strokeColor)
    }

    private fun updateSystemGestureExclusion() {
        if (width <= 0 || height <= 0) return
        // Android caps system gesture exclusion at 200 dp per edge; our handle/bar is <= 62 dp tall.
        systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
    }

    private fun updateStatusPulse(shouldPulse: Boolean) {
        if (!shouldPulse) {
            pulseAnimator?.cancel()
            pulseAnimator = null
            statusDot.alpha = 1f
            handleStatusBar.alpha = 1f
            return
        }
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ValueAnimator.ofFloat(0.45f, 1f).apply {
            duration = 700L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { anim ->
                val alpha = anim.animatedValue as Float
                statusDot.alpha = alpha
                handleStatusBar.alpha = alpha
            }
            start()
        }
    }

    private fun handleCollapsedTouch(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                isDragging = false
                longPressTriggered = false
                activeTouchFromExpanded = false
                cancelHandleLongPress()
                mainHandler.postDelayed(handleLongPressRunnable, longPressTimeoutMs)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (longPressTriggered) return true
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!isDragging && OverlayGeometry.shouldStartDrag(dx, dy, touchSlop)) {
                    cancelHandleLongPress()
                    isDragging = true
                    onDragStart(ev.rawX, ev.rawY)
                }
                if (isDragging) {
                    onDragMove(dx, dy, ev.rawX, ev.rawY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                cancelHandleLongPress()
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                when {
                    longPressTriggered -> Unit
                    isDragging -> onDragEnd(dx, dy, ev.rawX, ev.rawY, false)
                    else -> {
                        edgeHandleView.performClick()
                        onExpandClick()
                    }
                }
                isDragging = false
                longPressTriggered = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelHandleLongPress()
                isDragging = false
                longPressTriggered = false
                return true
            }
        }
        return false
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (currentDockMode == PillDockMode.COLLAPSED) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                isDragging = false
                activeTouchFromExpanded = true
                onUserInteraction()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!isDragging && OverlayGeometry.shouldStartDrag(dx, dy, touchSlop)) {
                    isDragging = true
                    onDragStart(ev.rawX, ev.rawY)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (currentDockMode == PillDockMode.COLLAPSED) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                isDragging = false
                activeTouchFromExpanded = true
                onUserInteraction()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!isDragging && OverlayGeometry.shouldStartDrag(dx, dy, touchSlop)) {
                    isDragging = true
                    onDragStart(event.rawX, event.rawY)
                }
                if (isDragging) {
                    onDragMove(dx, dy, event.rawX, event.rawY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (isDragging) {
                    onDragEnd(dx, dy, event.rawX, event.rawY, activeTouchFromExpanded)
                }
                isDragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun cancelHandleLongPress() {
        mainHandler.removeCallbacks(handleLongPressRunnable)
    }

    private fun createIconButton(
        iconRes: Int,
        description: String,
        onClick: () -> Unit,
    ): ImageButton = ImageButton(context).apply {
        setImageResource(iconRes)
        contentDescription = description
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val size = dp(34)
        layoutParams = LinearLayout.LayoutParams(size, size).apply {
            marginStart = dp(2)
            marginEnd = dp(2)
        }
        setPadding(dp(7), dp(7), dp(7), dp(7))
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(30, 255, 255, 255))
        }
        setOnClickListener { onClick() }
    }

    private fun dp(value: Int): Int = (value * density).toInt()

    companion object {
        const val HANDLE_WIDTH_DP = 14
        const val HANDLE_HEIGHT_DP = 62
    }
}
