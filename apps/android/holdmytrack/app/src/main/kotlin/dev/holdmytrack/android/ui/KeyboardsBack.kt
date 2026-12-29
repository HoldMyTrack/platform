package dev.holdmytrack.android.ui

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import java.util.Collections
import java.util.WeakHashMap

/**
 * Whether the keyboard's Back callback may be left in the app ([KeyboardsBack]): from the moment a
 * screen is left, or no window of the app has the focus, until a window without a text field in use
 * has been cleared of it.
 */
class BackLeftover {
    private var pending = false
    private var clearing = false

    /** A rotation keeps the keyboard, so nothing is left over. */
    fun screenLeft(rotating: Boolean) {
        if (!rotating) pending = true
    }

    /** No window of the app has the focus. In split screen that is all there is to tell by: the app
     *  stays resumed while another one is used (#1101). */
    fun focusLeft() {
        pending = true
    }

    /** Whether to clear the window that has the focus: not one where someone may be typing, whose
     *  keyboard would go, so that one leaves it to the next. */
    fun startClearing(typing: Boolean): Boolean {
        if (!pending || clearing || typing) return false
        clearing = true
        return true
    }

    /** [done] is false when the focus went elsewhere meanwhile: whatever has it is cleared instead. */
    fun cleared(done: Boolean) {
        clearing = false
        if (done) pending = false
    }
}

/**
 * Drops the keyboard's Back callback from the app after it was left. Left with the keyboard up, the
 * app is sent the keyboard's last messages after it has lost the focus; Android replays them on the
 * next window to get it, where the callback takes the first Back and does nothing, or moves on with
 * the focus to the window after (#1098). Android lets go of the callback when the view that has the
 * input is removed, so a view made for that takes the focus and goes. Whether the keyboard was up
 * isn't asked: on its way in, it doesn't show in the window's insets yet.
 */
class KeyboardsBack {
    private val leftover = BackLeftover()

    /** Not a view's own queue: a window gone meanwhile would never run it, and the clearing never end. */
    private val main = Handler(Looper.getMainLooper())

    private val watched: MutableSet<View> = Collections.newSetFromMap(WeakHashMap())

    /** Watches [activity]'s window, whose focus also changes as a dialog or a sheet over it opens
     *  and closes; [clear] then watches theirs, which another app can take the focus from. */
    fun watch(activity: Activity) = watch(activity.window.decorView)

    private fun watch(window: View) {
        // Posted, so a dialog that takes the focus from this window has it by then.
        if (watched.add(window)) window.viewTreeObserver.addOnWindowFocusChangeListener { main.post(::clear) }
    }

    fun screenLeft(rotating: Boolean) = leftover.screenLeft(rotating)

    private fun clear() {
        val windows = WindowInspector.getGlobalWindowViews()
        // Each of them, as the next one may not have the focus yet, and nothing else would tell when it does.
        windows.forEach(::watch)
        val focused = windows.firstOrNull { it.hasWindowFocus() } ?: return leftover.focusLeft()
        val window = focused as? ViewGroup ?: return
        val before = window.findFocus()
        if (!leftover.startClearing(typing = before?.onCheckIsTextEditor() == true)) return
        val view = View(window.context).apply {
            isFocusableInTouchMode = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        window.addView(view, 1, 1)
        view.requestFocus()
        // Posted, since the input moves to the view in a message of its own.
        main.post {
            val kept = view.isFocused
            val stayed = window.hasWindowFocus()
            // Removing a focused view hands the focus to the window's first field: the callback would
            // move there instead of going, and a cursor nobody asked for would show. Blocked for the
            // removal alone: a tap already on its way may open a form, whose field asks for the focus.
            val focusability = window.descendantFocusability
            window.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            window.removeView(view)
            window.descendantFocusability = focusability
            // Posted, since Android lets go in a message of its own too, if nothing has the focus by then.
            main.post {
                val free = kept && window.findFocus() == null
                if (free) before?.requestFocus()
                val done = free && stayed
                leftover.cleared(done)
                // The focus went to another view or a dialog, whose own call was refused meanwhile.
                if (!done) main.post(::clear)
            }
        }
    }
}
