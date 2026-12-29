package dev.holdmytrack.android.panel

import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.children
import androidx.core.view.isVisible
import dev.holdmytrack.android.R

/** The section headers of an editor's sheet [card]: a tap opens a section and closes the one open
 *  ([EditSections]). The window shows and hides what is under them in [onChange]. */
internal class SectionHeads(
    private val card: View,
    private val heads: Map<EditSection, ViewGroup>,
    private val room: RouteRoom,
    /** Whether a tap is taken: not while a save is out. */
    private val takesTaps: () -> Boolean,
    private val onChange: (was: EditSection?, now: EditSection?) -> Unit,
) {
    private val res = card.resources

    /** The section open, or null with all of them closed. */
    var open: EditSection? = null
        private set

    /** Something is being typed: a low screen has no height for the other headers above the keyboard. */
    private var typing = false

    /** The headers are there at all. */
    private var showing = true

    init {
        ViewCompat.setOnApplyWindowInsetsListener(card) { _, insets ->
            typing = insets.isVisible(WindowInsetsCompat.Type.ime())
            render()
            insets
        }
        for ((which, head) in heads) head.setOnClickListener { if (takesTaps()) show(EditSections.toggled(open, which)) }
    }

    /** Opens [next] in place of the section open. */
    fun show(next: EditSection?) {
        if (next == open) return
        val was = open
        open = next
        render()
        onChange(was, next)
    }

    /** The window opens on [section], with the headers or, with nothing to choose between, without. */
    fun start(section: EditSection?, showing: Boolean = true) {
        open = section
        this.showing = showing
        render()
    }

    private fun render() {
        val map = card.rootView.height / res.displayMetrics.density
        val shown = EditSections.headers(open, room.crowded(map, res.configuration.fontScale), typing)
        for ((which, head) in heads) {
            head.isVisible = showing && which in shown
            head.children.last().rotation = if (which == open) 180f else 0f
            ViewCompat.setStateDescription(head, res.getString(if (which == open) R.string.edit_section_open else R.string.edit_section_closed))
        }
    }
}
