package dev.holdmytrack.android.draw

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.animation.doOnEnd
import androidx.core.view.isVisible
import dev.holdmytrack.android.R

/** Where a drag of the fold leaves it. */
object FoldRules {
    /** A flick, in dp a second. */
    const val FLICK_DP = 400f

    /** Whether the fields end folded, let go at [height] of [full] and moving at [velocityDp], down
     *  being positive: a flick decides, otherwise the nearer end. */
    fun folds(height: Int, full: Int, velocityDp: Float): Boolean = when {
        velocityDp > FLICK_DP -> true
        velocityDp < -FLICK_DP -> false
        else -> height < full / 2
    }
}

/**
 * The drawing editor's fields between its header and its buttons, folded away by dragging the
 * header or tapping its grip. [frame] is as tall as is left showing, [fields] in it keeping their
 * own height, so they slide under the buttons instead of being laid out again.
 */
internal class FoldingFields(private val header: View, private val grip: View, private val frame: View, private val fields: View, private val onFold: () -> Unit) {
    var folded = false
        private set
    private val density = frame.resources.displayMetrics.density
    private var settling: ValueAnimator? = null

    init {
        grip.setOnClickListener { set(!folded) }
        followDrags()
    }

    /** The fields' own height: measured, since a folded frame isn't laid out. */
    private fun full(): Int {
        fields.measure(
            View.MeasureSpec.makeMeasureSpec((header.width).coerceAtLeast(1), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        return fields.measuredHeight
    }

    private fun height(px: Int) {
        frame.layoutParams = frame.layoutParams.apply { height = px }
    }

    fun set(next: Boolean, animate: Boolean = true) {
        stop()
        val changed = folded != next
        folded = next
        grip.contentDescription = grip.resources.getString(if (next) R.string.draw_unfold else R.string.draw_fold)
        if (changed && next) onFold()
        if (!animate || header.width == 0) return rest()
        val from = if (frame.isVisible) frame.height else 0
        val to = if (next) 0 else full()
        height(from)
        frame.isVisible = true
        settling = ValueAnimator.ofInt(from, to).setDuration(SETTLE_MS).apply {
            addUpdateListener { height(it.animatedValue as Int) }
            doOnEnd { if (settling === it) rest() }
            start()
        }
    }

    private fun stop() {
        // Let go first, so its end doesn't put the frame to rest.
        val running = settling
        settling = null
        running?.cancel()
    }

    private fun rest() {
        settling = null
        frame.isVisible = !folded
        height(ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    // A tap is passed on to the grip's own click.
    @SuppressLint("ClickableViewAccessibility")
    private fun followDrags() {
        val slop = ViewConfiguration.get(header.context).scaledTouchSlop
        var downY = 0f
        var start = 0
        var full = 0
        var dragging = false
        var speed: VelocityTracker? = null
        val listener = View.OnTouchListener { _, event ->
            // Raw: the header moves with the drag.
            val inScreen = MotionEvent.obtain(event).apply { setLocation(event.rawX, event.rawY) }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    dragging = false
                    speed = VelocityTracker.obtain()
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && kotlin.math.abs(event.rawY - downY) > slop) {
                        dragging = true
                        stop()
                        downY = event.rawY
                        start = if (frame.isVisible) frame.height else 0
                        full = full()
                        height(start)
                        frame.isVisible = true
                    }
                    if (dragging) height((start - (event.rawY - downY)).toInt().coerceIn(0, full))
                }
            }
            speed?.addMovement(inScreen)
            inScreen.recycle()
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                speed?.computeCurrentVelocity(1000)
                val velocity = (speed?.yVelocity ?: 0f) / density
                speed?.recycle()
                speed = null
                if (dragging) set(FoldRules.folds(frame.height, full, velocity)) else if (event.actionMasked == MotionEvent.ACTION_UP) grip.performClick()
            }
            true
        }
        grip.setOnTouchListener(listener)
        header.setOnTouchListener(listener)
    }

    private companion object {
        const val SETTLE_MS = 180L
    }
}
