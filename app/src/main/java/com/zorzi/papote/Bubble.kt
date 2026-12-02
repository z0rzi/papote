package com.zorzi.papote

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * The bubble's window, above the keyboard, against the left or right screen
 * edge. Tap: record until cancel or OK is tapped. Hold: record until let go,
 * cancelled when let go over cancel. Drag: move it; it snaps to the nearer edge.
 * For the first 3 s of a recording, a faint gear above the pill cancels and
 * opens the settings, when tapped or when a hold is let go over it; it then
 * fades away, so a long dictation can't be lost to it by mistake.
 *
 * An accessibility overlay: the accessibility service may draw it over every
 * app without the "display over other apps" permission.
 */
@SuppressLint("ClickableViewAccessibility")
class Bubble(
    private val service: AccessibilityService,
    private val prefs: Prefs,
    /** Runs the bubble's own callbacks: an exception escaping one would turn the service off. */
    private val guard: (() -> Unit) -> Unit,
    private val listener: Listener,
) {
    interface Listener {
        /** Tapped or held while idle: start recording. */
        fun onStart()
        fun onConfirm()
        fun onCancel()
        fun onSettings()
    }

    private enum class Gesture { NONE, PENDING, DRAG, HOLD }

    private val windowManager = service.getSystemService(WindowManager::class.java)
    private val dp = service.resources.displayMetrics.density
    private val bubbleSize = (64 * dp).toInt()
    private val defaultLift = (12 * dp).toInt()
    private val view = BubbleView(service).apply { onLeft = prefs.bubbleOnLeft }
    private val main = Handler(Looper.getMainLooper())
    private val params = overlayParams(bubbleSize, bubbleSize).apply {
        gravity = Gravity.TOP or Gravity.START
    }

    /** An overlay window that neither fades in or out nor animates its moves. */
    private fun overlayParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        windowAnimations = 0
        noMoveAnimation(this)
    }

    /**
     * The system animates an overlay's every move, so when the pill's window
     * shrank back to the bubble, its left edge sliding right, the bubble flicked
     * left and back. PRIVATE_FLAG_NO_MOVE_ANIMATION turns that off; it is hidden
     * from the SDK, hence the reflection.
     */
    private fun noMoveAnimation(params: WindowManager.LayoutParams) {
        try {
            val field = WindowManager.LayoutParams::class.java.getField("privateFlags")
            field.setInt(params, field.getInt(params) or 0x40)
        } catch (e: Exception) {
            // Hidden APIs may close: the bubble then just flicks.
            Log.w(DictationService.TAG, "No PRIVATE_FLAG_NO_MOVE_ANIMATION", e)
        }
    }

    private val gearSize = (40 * dp).toInt()
    private val gear = GearView(service)
    private val gearParams = overlayParams(gearSize, gearSize)
    private var gearShown = false
    /** Fading out: no longer reachable. */
    private var gearLeaving = false
    private val gearTimeout = object : Runnable {
        override fun run() = guard {
            if (!gearShown) return@guard
            // Not from under a finger about to let go on it.
            if (gear.armed) return@guard run { main.postDelayed(this, 300) }
            gearLeaving = true
            gear.animate().alpha(0f).setDuration(250).withEndAction { guard(::hideGear) }.start()
        }
    }

    private var shown = false
    /** Fading out before its removal: no longer reachable. */
    private var leaving = false
    private var keyboardTop: Int? = null
    private var gesture = Gesture.NONE
    private var expander: ValueAnimator? = null
    private var snapper: ValueAnimator? = null

    private val screenWidth get() = service.resources.displayMetrics.widthPixels
    private val pillWidth get() = min((240 * dp).toInt(), screenWidth)

    val state get() = view.state

    fun setLevel(level: Float) {
        view.targetLevel = level
    }

    /** The pill opens. */
    fun recording() {
        view.cancelArmed = false
        view.state = BubbleView.State.RECORDING
        resize(pillWidth)
        animateExpansion(1f)
        showGear()
        settleAlpha()
    }

    /** The pill closes into a spinner. */
    fun transcribing() {
        view.state = BubbleView.State.TRANSCRIBING
        collapse()
    }

    fun idle() {
        view.state = BubbleView.State.IDLE
        collapse()
        settleAlpha()
    }

    /** Faint while it just waits, so it hides less of what is under it. */
    private fun restingAlpha() =
        if (view.state == BubbleView.State.IDLE && gesture == Gesture.NONE) IDLE_ALPHA else 1f

    /** Fades to its resting opacity; not while fading out, which it would stop. */
    private fun settleAlpha() {
        if (!shown || leaving) return
        view.animate().alpha(restingAlpha()).setDuration(FADE_MILLIS).start()
    }

    private fun collapse() {
        view.cancelArmed = false
        hideGear()
        animateExpansion(0f) { if (view.state != BubbleView.State.RECORDING) resize(bubbleSize) }
    }

    init {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        val hold = Runnable {
            gesture = Gesture.HOLD
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener.onStart()
        }
        gear.setOnClickListener { if (view.state == BubbleView.State.RECORDING) settings() }
        view.setOnTouchListener { _, e ->
            guard {
                if (leaving) return@guard run { gesture = Gesture.NONE }
                if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                    // At once under the finger, even midway through a fade.
                    view.animate().cancel()
                    view.alpha = 1f
                }
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = e.rawX; downY = e.rawY
                        startX = left(); startY = params.y
                        gesture = Gesture.PENDING
                        if (view.state == BubbleView.State.IDLE) {
                            main.postDelayed(hold, ViewConfiguration.getLongPressTimeout().toLong())
                        }
                    }
                    MotionEvent.ACTION_MOVE -> when (gesture) {
                        Gesture.PENDING -> if (view.state == BubbleView.State.IDLE && hypot(e.rawX - downX, e.rawY - downY) > slop) {
                            main.removeCallbacks(hold)
                            snapper?.cancel()
                            gesture = Gesture.DRAG
                            // Free to move: placed from the left edge until it snaps back.
                            params.gravity = Gravity.TOP or Gravity.START
                        }
                        Gesture.DRAG -> {
                            params.x = startX + (e.rawX - downX).toInt()
                            params.y = startY + (e.rawY - downY).toInt()
                            update()
                        }
                        Gesture.HOLD -> if (view.state == BubbleView.State.RECORDING) {
                            val settings = towardsGear(e.rawX, e.rawY)
                            val cancel = !settings && pastCancel(e.rawX)
                            if (settings != gear.armed || cancel != view.cancelArmed) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            gear.armed = settings
                            view.cancelArmed = cancel
                        }
                        Gesture.NONE -> Unit
                    }
                    MotionEvent.ACTION_UP -> {
                        main.removeCallbacks(hold)
                        when (gesture) {
                            Gesture.DRAG -> snap()
                            Gesture.HOLD -> when {
                                gear.armed -> settings()
                                view.cancelArmed -> cancel()
                                else -> confirm()
                            }
                            Gesture.PENDING -> when (view.state) {
                                BubbleView.State.IDLE -> {
                                    view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                                    listener.onStart()
                                }
                                BubbleView.State.RECORDING -> if (overCancel(e.rawX)) cancel() else confirm()
                                BubbleView.State.TRANSCRIBING -> Unit
                            }
                            Gesture.NONE -> Unit
                        }
                        gesture = Gesture.NONE
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        main.removeCallbacks(hold)
                        // Taken away by the system mid-hold: keep what was said.
                        if (gesture == Gesture.HOLD) confirm()
                        if (gesture == Gesture.DRAG) snap()
                        gesture = Gesture.NONE
                    }
                }
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) settleAlpha()
            }
            true
        }
    }

    private fun confirm() {
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        listener.onConfirm()
    }

    private fun cancel() {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener.onCancel()
    }

    private fun settings() {
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        listener.onSettings()
    }

    /** A tap on the cancel button. */
    private fun overCancel(rawX: Float) = view.isOverCancel(rawX - left(), params.width)

    /** A held finger slid onto the cancel button, or beyond it. */
    private fun pastCancel(rawX: Float) = view.isPastCancel(rawX - left(), params.width)

    /** The gear's centre on screen, above OK. */
    private fun gearCenter(): Pair<Float, Float> {
        val fromEdge = gearParams.x + gearSize / 2f
        val x = if (view.onLeft) fromEdge else screenWidth - fromEdge
        return x to gearParams.y + gearSize / 2f
    }

    /** A held finger slid up to the gear's height, or above it, roughly under it. */
    private fun towardsGear(rawX: Float, rawY: Float): Boolean {
        if (!gearShown || gearLeaving) return false
        val (x, y) = gearCenter()
        return rawY <= y + gearSize * 0.5f && abs(rawX - x) <= 56 * dp
    }

    private fun placeGear() {
        gearParams.gravity = Gravity.TOP or if (view.onLeft) Gravity.START else Gravity.END
        // Centred above OK.
        gearParams.x = (view.confirmInset - gearSize / 2f).toInt()
        gearParams.y = (params.y + view.pillTop - 6 * dp - gearSize).toInt().coerceAtLeast(0)
    }

    private fun showGear() {
        if (!shown) return
        hideGear()
        placeGear()
        windowManager.addView(gear, gearParams)
        gearShown = true
        main.postDelayed(gearTimeout, GEAR_MILLIS)
    }

    /** Follows the pill when the keyboard moves it. */
    private fun moveGear() {
        if (!gearShown) return
        placeGear()
        windowManager.updateViewLayout(gear, gearParams)
    }

    private fun hideGear() {
        main.removeCallbacks(gearTimeout)
        gearLeaving = false
        if (gearShown) {
            // Removed before it is reset: reset while still on screen, it
            // flashed back to full opacity for a frame at the end of its fade-out.
            windowManager.removeViewImmediate(gear)
            gearShown = false
        }
        gear.reset()
    }

    /**
     * Shows the bubble, fading in, or moves it, to sit above a keyboard whose
     * top edge is at `top`.
     */
    fun showAbove(top: Int) {
        keyboardTop = top
        if (leaving) {
            leaving = false
            settleAlpha()
        }
        if (gesture == Gesture.DRAG || snapper?.isRunning == true) return
        val gravity = params.gravity
        dock()
        val lift = prefs.bubbleLift.takeIf { it >= 0 } ?: defaultLift
        val y = (top - bubbleSize - lift).coerceAtLeast(0)
        if (shown && params.gravity == gravity && params.y == y) return
        params.y = y
        if (shown) update()
        else {
            view.alpha = 0f
            windowManager.addView(view, params)
            shown = true
            settleAlpha()
        }
        moveGear()
    }

    /** Fades out where it is, then is removed, unless showAbove brings it back meanwhile. */
    fun fadeOut() {
        if (!shown || leaving || gesture == Gesture.DRAG) return
        leaving = true
        view.animate().alpha(0f).setDuration(FADE_MILLIS).withEndAction {
            guard {
                if (view.state == BubbleView.State.IDLE) hide()
                // A hold begun just before the fade started a recording: keep it on screen.
                else {
                    leaving = false
                    settleAlpha()
                }
            }
        }.start()
    }

    fun hide() {
        if (!shown || gesture == Gesture.DRAG) return
        view.animate().cancel()
        expander?.cancel()
        snapper?.cancel()
        main.removeCallbacksAndMessages(null)
        gesture = Gesture.NONE
        dock()
        hideGear()
        // Removed at once, before it is reset: removeView let a frame be drawn
        // first, and the end of a fade-out flashed back to full opacity.
        // Faded out, it stays transparent: showAbove fades it back in.
        windowManager.removeViewImmediate(view)
        shown = false
        leaving = false
        view.expansion = 0f
        params.width = bubbleSize
    }

    /** Placed from its own screen edge, at 0, so a resize keeps it against that edge. */
    private fun dock() {
        params.gravity = Gravity.TOP or if (view.onLeft) Gravity.START else Gravity.END
        params.x = 0
    }

    /** The window's left edge on screen. */
    private fun left() =
        if (params.gravity and Gravity.RELATIVE_HORIZONTAL_GRAVITY_MASK == Gravity.END) screenWidth - params.width - params.x
        else params.x

    /** Widens or narrows the window, keeping it against its edge. */
    private fun resize(width: Int) {
        params.width = width
        if (gesture != Gesture.DRAG && snapper?.isRunning != true) dock()
        update()
    }

    private fun update() {
        if (shown) windowManager.updateViewLayout(view, params)
    }

    private fun animateExpansion(to: Float, then: () -> Unit = {}) {
        expander?.cancel()
        expander = ValueAnimator.ofFloat(view.expansion, to).apply {
            duration = 180
            interpolator = DecelerateInterpolator()
            addUpdateListener { view.expansion = it.animatedValue as Float }
            var cancelled = false
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) = guard { if (!cancelled) then() }
            })
            start()
        }
    }

    /** To the nearer screen edge, remembered with the height above the keyboard. */
    private fun snap() {
        val onLeft = params.x + params.width / 2 < screenWidth / 2
        view.onLeft = onLeft
        prefs.bubbleOnLeft = onLeft
        keyboardTop?.let { prefs.bubbleLift = (it - bubbleSize - params.y).coerceAtLeast(0) }
        snapper = ValueAnimator.ofInt(params.x, if (onLeft) 0 else screenWidth - params.width).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                guard {
                    params.x = it.animatedValue as Int
                    update()
                }
            }
            // The same spot, now placed from its edge.
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = guard {
                    dock()
                    update()
                }
            })
            start()
        }
    }

    private companion object {
        /** How long the gear stays reachable after a recording starts. */
        const val GEAR_MILLIS = 3000L
        const val FADE_MILLIS = 150L
        const val IDLE_ALPHA = 0.7f
    }
}
