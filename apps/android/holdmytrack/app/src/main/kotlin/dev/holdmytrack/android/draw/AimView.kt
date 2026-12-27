package dev.holdmytrack.android.draw

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.toColorInt
import dev.holdmytrack.android.map.RouteEditOverlay

/** The dot the map moves under while a point is placed, and a dashed line to each point it would be
 *  joined to. A view over the map rather than a layer, so it stays still while the map moves. */
class AimView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private var dot: PointF? = null
    private var ends: List<PointF> = emptyList()

    private val dashes = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RouteEditOverlay.ACCENT.toColorInt()
        style = Paint.Style.STROKE
        strokeWidth = 3 * density
        pathEffect = DashPathEffect(floatArrayOf(7 * density, 5 * density), 0f)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
    }
    private val centre = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }

    /** The dot at [at] joined to [ends], or nothing with null. */
    fun show(at: PointF?, ends: List<PointF>) {
        dot = at
        this.ends = ends
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val at = dot ?: return
        for (end in ends) canvas.drawLine(end.x, end.y, at.x, at.y, dashes)
        canvas.drawCircle(at.x, at.y, 9 * density, fill)
        canvas.drawCircle(at.x, at.y, 9 * density, ring)
        canvas.drawCircle(at.x, at.y, 2.5f * density, centre)
    }
}
