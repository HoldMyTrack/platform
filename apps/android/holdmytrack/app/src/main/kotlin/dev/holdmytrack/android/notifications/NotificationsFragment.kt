package dev.holdmytrack.android.notifications

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.YouPage
import dev.holdmytrack.android.net.AppNotification
import dev.holdmytrack.android.youTab
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The notifications' list (`apps/docs/SPEC.md` FR-2.13), a page of the You tab. Showing it clears
 * the badge's count; a row stays unread until tapped or marked read.
 */
class NotificationsFragment : Fragment(R.layout.fragment_notifications), YouPage {

    /** A row as drawn: what its look depends on. */
    private data class Row(val notification: AppNotification, val expanded: Boolean)

    private val rows = Rows()
    private val foot = Foot()
    private lateinit var recycler: RecyclerView
    private lateinit var empty: TextView
    private lateinit var bar: MaterialToolbar
    private val changed: () -> Unit = ::render

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!Notifications.offered) youTab?.leave()
        bar = view.findViewById(R.id.page_bar)
        bar.setTitle(R.string.notifications)
        bar.inflateMenu(R.menu.notifications)
        bar.setOnMenuItemClickListener {
            Notifications.markAllRead()
            true
        }
        empty = view.findViewById(R.id.notifications_empty)
        recycler = view.findViewById(R.id.notifications_list)
        recycler.adapter = ConcatAdapter(rows, foot)
        render()
    }

    override fun onResume() {
        super.onResume()
        Notifications.addListener(changed)
        if (youTab?.isHidden != true) Notifications.listOpened()
        render()
    }

    override fun onPause() {
        Notifications.removeListener(changed)
        Notifications.listClosed()
        super.onPause()
    }

    override fun onTabHidden(hidden: Boolean) = if (hidden) Notifications.listClosed() else Notifications.listOpened()

    private fun render() {
        val list = Notifications.rows
        // A row inserted above the first visible one would stay out of view.
        val atTop = !recycler.canScrollVertically(-1)
        val firstBefore = rows.currentList.firstOrNull()?.notification?.id
        rows.submitList(list.orEmpty().map { Row(it, it.id in Notifications.expanded) }) {
            if (atTop && rows.currentList.firstOrNull()?.notification?.id != firstBefore) recycler.scrollToPosition(0)
        }
        empty.isVisible = list?.isEmpty() == true
        bar.menu.findItem(R.id.notifications_read_all).isVisible = Notifications.unread > 0
        foot.shown = Notifications.hasMore
    }

    private fun open(screen: NotificationRules.Screen) {
        (activity as? MainActivity)?.openNotification(screen)
    }

    private inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val main: View = view.findViewById(R.id.notification_main)
        val dot: View = view.findViewById(R.id.notification_dot)
        val text: TextView = view.findViewById(R.id.notification_text)
        val time: TextView = view.findViewById(R.id.notification_time)
        val read: View = view.findViewById(R.id.notification_read)
        val mark: ImageView = view.findViewById(R.id.notification_mark)
        val details: LinearLayout = view.findViewById(R.id.notification_details)

        fun bind(row: Row) {
            val n = row.notification
            val screen = n.target.screen()
            val tap = NotificationRules.tap(NotificationRules.Place.LIST, n.items.size, opens = screen != null)
            dot.visibility = if (n.read) View.INVISIBLE else View.VISIBLE
            dot.backgroundTintList = itemView.context.getColorStateList(if (n.failed) R.color.hmt_danger else R.color.hmt_accent_strong)
            text.text = n.text
            text.setTextAppearance(if (n.read) R.style.TextAppearance_HoldMyTrack_Notification else R.style.TextAppearance_HoldMyTrack_Notification_Unread)
            time.text = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(n.at)
            main.stateDescription = getString(R.string.notifications_unread).takeIf { !n.read }
            main.setOnClickListener {
                Notifications.markRead(n)
                when (tap) {
                    NotificationRules.Tap.EXPAND -> Notifications.toggle(n.id)
                    NotificationRules.Tap.OPEN -> screen?.let(::open)
                    else -> Unit
                }
            }
            read.isVisible = !n.read
            read.setOnClickListener { Notifications.markRead(n) }
            mark.isVisible = tap == NotificationRules.Tap.EXPAND || tap == NotificationRules.Tap.OPEN
            mark.setImageResource(if (tap == NotificationRules.Tap.EXPAND) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right)
            mark.rotation = if (tap == NotificationRules.Tap.EXPAND && row.expanded) 180f else 0f
            details.isVisible = row.expanded && n.items.isNotEmpty()
            details.removeAllViews()
            if (details.isVisible) fill(n, screen)
        }

        /** Its files, each with its reason or existing track, then Library when that's where it leads. */
        private fun fill(n: AppNotification, screen: NotificationRules.Screen?) {
            for (item in n.items) {
                val view = layoutInflater.inflate(R.layout.item_notification_file, details, false)
                val title = view.findViewById<TextView>(R.id.notification_file_title)
                title.text = item.title
                title.isVisible = item.title.isNotEmpty()
                view.findViewById<TextView>(R.id.notification_file_text).text = item.text
                val to = item.target.screen()
                if (to != null) {
                    title.setTextColor(view.context.getColor(R.color.hmt_accent_strong))
                    view.setOnClickListener { open(to) }
                }
                details.addView(view)
            }
            if (screen is NotificationRules.Screen.Library) {
                val link = layoutInflater.inflate(R.layout.item_notification_library, details, false)
                link.setOnClickListener { open(screen) }
                details.addView(link)
            }
        }
    }

    private inner class Rows : ListAdapter<Row, Holder>(DIFF) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(layoutInflater.inflate(R.layout.item_notification, parent, false))
        override fun onBindViewHolder(holder: Holder, position: Int) = holder.bind(getItem(position))
    }

    /** Show more, under the rows while there are older ones. */
    private inner class Foot : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var shown = false
            set(value) {
                if (field == value) return
                field = value
                if (value) notifyItemInserted(0) else notifyItemRemoved(0)
            }

        override fun getItemCount() = if (shown) 1 else 0
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(layoutInflater.inflate(R.layout.item_notifications_more, parent, false)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val button = holder.itemView.findViewById<View>(R.id.notifications_more)
            button.isEnabled = true
            button.setOnClickListener {
                button.isEnabled = false
                Notifications.more { button.isEnabled = true }
            }
        }
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(a: Row, b: Row) = a.notification.id == b.notification.id
            override fun areContentsTheSame(a: Row, b: Row) = a == b
        }
    }
}
