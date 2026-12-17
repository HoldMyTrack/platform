package dev.holdmytrack.android.notifications

import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import dev.holdmytrack.android.R

/**
 * The pop-ups over the bottom bar on any tab (`apps/docs/SPEC.md` FR-2.13), drawn from
 * [Notifications.popUps] while [activity] is in front. Their time runs only while they can be seen:
 * not under a dialog, a menu or a sheet with a window of its own, behind the keyboard, nor while the bar they stand on
 * is gone because an editor has the map.
 */
class NotificationPopUps(
    private val activity: AppCompatActivity,
    private val stack: LinearLayout,
    /** Opens the list, where a notification's files are. */
    private val onList: () -> Unit,
    private val onOpen: (NotificationRules.Screen) -> Unit,
) : DefaultLifecycleObserver {

    private val changed: () -> Unit = ::render
    private var drawn: List<Notifications.PopUp> = emptyList()

    private val tick = object : Runnable {
        override fun run() {
            if (inSight()) Notifications.sighted(TICK_MS * NotificationRules.POP_UP_MS / stay())
            if (drawn.isNotEmpty()) stack.postDelayed(this, TICK_MS)
        }
    }

    private fun inSight(): Boolean = stack.isShown && activity.hasWindowFocus() &&
        ViewCompat.getRootWindowInsets(stack)?.isVisible(WindowInsetsCompat.Type.ime()) != true

    init {
        activity.lifecycle.addObserver(this)
    }

    override fun onResume(owner: LifecycleOwner) {
        Notifications.addListener(changed)
        render()
        stack.removeCallbacks(tick)
        stack.postDelayed(tick, TICK_MS)
    }

    override fun onPause(owner: LifecycleOwner) {
        Notifications.removeListener(changed)
        stack.removeCallbacks(tick)
    }

    /** How long a success stays: longer for someone whose accessibility settings ask for it. */
    private fun stay(): Long = activity.getSystemService(AccessibilityManager::class.java)
        .getRecommendedTimeoutMillis(NotificationRules.POP_UP_MS.toInt(), AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        .toLong()

    private fun render() {
        val now = Notifications.popUps
        if (now == drawn) return
        val idle = drawn.isEmpty()
        drawn = now
        stack.removeAllViews()
        for (popUp in now) stack.addView(view(popUp))
        if (idle) {
            stack.removeCallbacks(tick)
            stack.postDelayed(tick, TICK_MS)
        }
    }

    private fun view(popUp: Notifications.PopUp): View {
        val n = popUp.notification
        val view = activity.layoutInflater.inflate(R.layout.item_notification_pop_up, stack, false)
        view.findViewById<View>(R.id.pop_up_edge).setBackgroundColor(activity.getColor(if (n.failed) R.color.hmt_danger else R.color.hmt_accent_strong))
        view.findViewById<TextView>(R.id.pop_up_text).text = n.text
        val screen = n.target.screen()
        view.setOnClickListener {
            Notifications.close(popUp)
            Notifications.markRead(n)
            when (NotificationRules.tap(NotificationRules.Place.POP_UP, n.items.size, opens = screen != null)) {
                NotificationRules.Tap.LIST -> {
                    Notifications.expand(n.id)
                    onList()
                }
                NotificationRules.Tap.OPEN -> screen?.let(onOpen)
                else -> Unit
            }
        }
        view.findViewById<View>(R.id.pop_up_close).setOnClickListener { Notifications.close(popUp) }
        return view
    }

    private companion object {
        const val TICK_MS = 250L
    }
}
