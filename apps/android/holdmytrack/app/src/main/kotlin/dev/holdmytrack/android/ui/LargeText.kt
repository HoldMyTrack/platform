package dev.holdmytrack.android.ui

import android.content.res.Resources
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButtonToggleGroup

/**
 * The phone's font size turned up past [THRESHOLD] (Settings → Display → Font size): rows laid
 * out for the default size — a label beside a control, four numbers across — no longer fit, and
 * the screens that have them stack them instead ([stack]) rather than breaking words mid-way.
 */
object LargeText {

    /** 1.3× — where the You tab's labels first broke on a 412dp phone. */
    private const val THRESHOLD = 1.3f

    fun isOn(res: Resources): Boolean = isOn(res.configuration.fontScale)

    /**
     * [view]'s text at the [sizeRes] dimen (in sp) grown by the whole font scale ([fullyScaled]), as
     * iOS grows its small text: Android 14+ scales sizes non-linearly, so a 10sp label barely grows
     * at 1.3× while the text beside it does.
     */
    fun scaleFully(view: TextView, sizeRes: Int) {
        val value = TypedValue().also { view.resources.getValue(sizeRes, it, true) }
        view.setTextSize(TypedValue.COMPLEX_UNIT_DIP, fullyScaled(TypedValue.complexToFloat(value.data), view.resources.configuration.fontScale))
    }

    /** A text size of [sp] at font scale [scale], in dp: the whole scale, never the curve. */
    fun fullyScaled(sp: Float, scale: Float): Float = sp * scale

    /** [scale]: the font scale. Cases in `testdata/client-rules/large-text.json`. */
    fun isOn(scale: Float): Boolean = scale >= THRESHOLD

    /**
     * [row] as a column when the text is large, or when its parts don't fit side by side at this
     * size and language ([RowStacks]): a translation wider than English squeezes a label to a
     * letter a line well below [THRESHOLD]. Checked at each layout until it stacks, since a row's
     * text can arrive after its first (You's numbers wait for the account's).
     */
    fun stack(row: LinearLayout) {
        if (isOn(row.resources)) return stackNow(row)
        row.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, oldL: Int, oldT: Int, oldR: Int, oldB: Int) {
                // A row laid out with no width yet, as a parent still measuring can, says nothing.
                if (row.width == 0 || fits(row)) return
                row.removeOnLayoutChangeListener(this)
                // After this layout pass: new layout params mid-pass would wait for the next one.
                row.post { stackNow(row) }
            }
        })
    }

    /** Whether [row]'s visible children fit across it without breaking a word: weighted alike,
     *  each gets the same share of what their margins leave, else each its own width. */
    private fun fits(row: LinearLayout): Boolean {
        val children = visible(row)
        val equal = allWeighted(children)
        val widths = children.map { child ->
            needed(child, wraps = (child.layoutParams as LinearLayout.LayoutParams).weight > 0f) + if (equal) 0f else margins(child)
        }
        // Shared by weight, the margins come off the row first and the rest is split alike.
        val available = row.width - row.paddingStart - row.paddingEnd - if (equal) children.sumOf { margins(it).toDouble() }.toFloat() else 0f
        return !RowStacks.stacks(widths, gap(row), available, if (equal) RowShares.EQUAL else RowShares.NATURAL)
    }

    /**
     * The narrowest [view] can be without breaking a word. A part the row sizes by weight [wraps]:
     * its text may take more lines, so its widest word counts; a row of such parts sharing alike
     * needs its widest times their count. Anything else keeps the one line the row gives it first.
     */
    private fun needed(view: View, wraps: Boolean): Float = when {
        view is TextView && wraps && view.maxLines != 1 ->
            (view.text?.split(Regex("\\s+"))?.maxOfOrNull { view.paint.measureText(it) } ?: 0f) + view.totalPaddingStart + view.totalPaddingEnd
        view is LinearLayout && view.orientation == LinearLayout.HORIZONTAL && visible(view).size > 1 && allWeighted(visible(view)) -> {
            val parts = visible(view)
            // Each the widest's share of what the margins leave, the margins on top.
            parts.maxOf { needed(it, wraps = true) } * parts.size + parts.sumOf { margins(it).toDouble() }.toFloat() +
                gap(view) * (parts.size - 1) + view.paddingStart + view.paddingEnd
        }
        view is LinearLayout && view.orientation == LinearLayout.VERTICAL && wraps ->
            (visible(view).maxOfOrNull { needed(it, wraps = true) + margins(it) } ?: 0f) + view.paddingStart + view.paddingEnd
        else -> oneLine(view)
    }

    /** [view]'s width on one line, worked out from its text and its children's, never by measuring
     *  it: a measure during layout would leave a text drawn at the wrong width until the next. */
    private fun oneLine(view: View): Float = when {
        view is TextView ->
            maxOf(view.minimumWidth.toFloat(), view.paint.measureText(view.text?.toString().orEmpty()) + view.totalPaddingStart + view.totalPaddingEnd)
        view is LinearLayout && view.orientation == LinearLayout.HORIZONTAL -> {
            val parts = visible(view)
            parts.sumOf { (oneLine(it) + margins(it)).toDouble() }.toFloat() + gap(view) * maxOf(parts.size - 1, 0) + view.paddingStart + view.paddingEnd
        }
        view is ViewGroup -> (visible(view).maxOfOrNull { oneLine(it) + margins(it) } ?: 0f) + view.paddingStart + view.paddingEnd
        else -> view.width.toFloat()
    }

    private fun visible(group: ViewGroup) = (0 until group.childCount).map(group::getChildAt).filter { it.visibility != View.GONE }

    private fun allWeighted(children: List<View>) = children.all { (it.layoutParams as? LinearLayout.LayoutParams)?.weight?.let { w -> w > 0f } == true }

    private fun margins(view: View) = (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { it.marginStart + it.marginEnd }?.toFloat() ?: 0f

    /** The divider between two of [row]'s children, the only gap these rows put between them. */
    private fun gap(row: LinearLayout): Float =
        (if (row.showDividers and LinearLayout.SHOW_DIVIDER_MIDDLE != 0) row.dividerDrawable?.intrinsicWidth ?: 0 else 0).toFloat()

    /**
     * [row] as a column: each child that shared the row's width by weight takes the whole width
     * instead, and loses the start margin that spaced it from the one before, which now sits
     * above it — with a little room between them. A segmented control (Theme's) spans the row too,
     * its segments sharing it alike, as iOS's does.
     */
    private fun stackNow(row: LinearLayout) {
        row.orientation = LinearLayout.VERTICAL
        val gap = (4 * row.resources.displayMetrics.density).toInt()
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            val params = child.layoutParams as LinearLayout.LayoutParams
            if (params.width == 0 || child is MaterialButtonToggleGroup) {
                params.width = ViewGroup.LayoutParams.MATCH_PARENT
                params.weight = 0f
            }
            if (child is MaterialButtonToggleGroup) {
                for (j in 0 until child.childCount) {
                    val segment = child.getChildAt(j)
                    segment.layoutParams = (segment.layoutParams as LinearLayout.LayoutParams).apply {
                        width = 0
                        weight = 1f
                    }
                }
            }
            if (i > 0) {
                params.marginStart = 0
                if (row.showDividers == LinearLayout.SHOW_DIVIDER_NONE) params.topMargin = gap
            }
            child.layoutParams = params
        }
    }
}
