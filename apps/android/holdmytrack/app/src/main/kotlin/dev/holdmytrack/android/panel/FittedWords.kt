package dev.holdmytrack.android.panel

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.marginEnd
import androidx.core.view.marginStart
import com.google.android.material.button.MaterialButtonToggleGroup
import dev.holdmytrack.android.R
import kotlin.math.ceil
import kotlin.math.floor

/** Fits words on their [rows]: large text may not, and then those of all rows get smaller together,
 *  rather than being cut. */
internal class FittedWords(private val rows: List<List<TextView>>) {
    /** Their text sizes with room enough, in pixels. */
    private val full = rows.flatten().associateWith { it.textSize }

    /** Fits each row in its width of [widths]. */
    fun fit(widths: List<Int>) {
        val share = share(widths)
        if (share > 0) for ((word, size) in full) word.setTextSize(TypedValue.COMPLEX_UNIT_PX, floor(size * share.coerceAtMost(1f)))
    }

    /** How much of their full size the words can have. */
    fun share(widths: List<Int>): Float = rows.zip(widths).minOf { (words, width) ->
        val room = width - words.sumOf { it.paddingLeft + it.paddingRight }
        room.toFloat() / words.sumOf { ceil(it.paint.measureText(it.text.toString()) * full.getValue(it) / it.textSize).toInt() }
    }
}

/** Route's header [head] in an editor's sheet: its title, its [modes] and its arrow, and on a phone on
 *  its side [steps], which leaves the dot some map. */
internal class RouteHead(private val head: LinearLayout, private val modes: MaterialButtonToggleGroup, private val steps: LinearLayout, private val sideways: Boolean) {
    private val title = head.children.first() as TextView
    private val arrow: View = head.children.last()
    private val modeWords = modes.children.filterIsInstance<Button>().toList()
    private val words = FittedWords(listOf(listOf(title) + modeWords + if (sideways) steps.children.filterIsInstance<Button>().toList() else emptyList()))

    init {
        if (sideways) takeSteps()
        head.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) head.post(::fit)
        }
    }

    /** Each part has the width of its words, and what's left over is shared. */
    private fun takeSteps() {
        val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        (steps.parent as ViewGroup).removeView(steps)
        head.addView(steps, head.indexOfChild(modes) + 1, LinearLayout.LayoutParams(wrap, wrap, 4f))
        title.layoutParams = LinearLayout.LayoutParams(wrap, wrap, 1f)
        for (step in steps.children) step.layoutParams = LinearLayout.LayoutParams(wrap, wrap, 1f)
    }

    private fun fit() {
        val room = listOf(head.width - head.paddingLeft - head.paddingRight - arrow.width - listOf(modes, arrow).sumOf { it.marginStart + it.marginEnd })
        pad(R.dimen.hmt_space_12)
        if (words.share(room) < 1) pad(R.dimen.hmt_space_6)
        words.fit(room)
    }

    private fun pad(side: Int) {
        val px = head.resources.getDimensionPixelSize(side)
        for (mode in modeWords) mode.setPadding(px, mode.paddingTop, px, mode.paddingBottom)
    }
}
