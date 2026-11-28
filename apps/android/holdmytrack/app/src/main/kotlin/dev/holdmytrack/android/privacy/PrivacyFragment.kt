package dev.holdmytrack.android.privacy

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.view.isEmpty
import androidx.fragment.app.Fragment
import com.google.android.material.appbar.MaterialToolbar
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.YouPage
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.PrivateLocation
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.panel.PrivateLocationEditor
import dev.holdmytrack.android.youTab

/**
 * Privacy, from the You tab: the account's Private locations (`docs/SPEC.md` FR-7.1), each a
 * row with its circle drawn small ([CirclePreviewView]) that opens the editor on the map
 * ([PrivateLocationEditor], through `MainActivity.editPrivateLocation`), and Add a location on
 * the map, and how many tracks they hide entirely (the list's Private rows); then what
 * HoldMyTrack keeps, three facts; then Download your data ([DataExportFragment]) and the privacy
 * policy. A page of the You tab, the bottom bar under it ([dev.holdmytrack.android.YouTabFragment]).
 * The list and the count are read each time the screen shows.
 *
 * The demo account sees its locations but can't change them: no Add, no chevrons, rows that
 * don't open, and no download — its data is deleted within the day.
 */
class PrivacyFragment : Fragment(R.layout.fragment_privacy), YouPage {

    private lateinit var note: TextView
    private lateinit var rows: LinearLayout
    private lateinit var hidden: TextView

    private val readOnly get() = Session.isDemo

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!Session.isSignedIn) youTab?.leave()
        view.findViewById<MaterialToolbar>(R.id.page_bar).setTitle(R.string.menu_privacy)
        note = view.findViewById(R.id.privacy_note)
        rows = view.findViewById(R.id.privacy_rows)
        hidden = view.findViewById(R.id.privacy_hidden)
        view.findViewById<View>(R.id.privacy_add).apply {
            visibility = if (readOnly) View.GONE else View.VISIBLE
            setOnClickListener { edit(PrivateLocationEditor.NEW) }
        }
        view.findViewById<View>(R.id.privacy_reprocess).visibility = if (readOnly) View.GONE else View.VISIBLE
        view.findViewById<View>(R.id.privacy_download).apply {
            visibility = if (readOnly) View.GONE else View.VISIBLE
            setOnClickListener { youTab?.push(DataExportFragment()) }
        }
        view.findViewById<View>(R.id.privacy_policy).setOnClickListener {
            CustomTabsIntent.Builder().build().launchUrl(requireContext(), HoldMyTrackApi.webPageUri("/privacy"))
        }
    }

    override fun onResume() {
        super.onResume()
        if (youTab?.isHidden != true) read()
    }

    /** The tab shown again: another tab can have changed the locations, a sync the count. */
    override fun onTabHidden(hidden: Boolean) {
        if (!hidden) read()
    }

    private fun read() {
        if (!Session.isSignedIn) return youTab?.leave() ?: Unit
        if (rows.isEmpty()) showNote(getString(R.string.panel_loading))
        HoldMyTrackApi.privateLocations { result ->
            if (view == null) return@privateLocations
            result.onSuccess {
                render(it)
                if (it.isNotEmpty()) showHidden()
            }.onFailure {
                showNote(FailureText.of(it, getString(R.string.map_unreachable)), failed = true)
            }
        }
    }

    private fun render(locations: List<PrivateLocation>) {
        rows.removeAllViews()
        rows.visibility = if (locations.isEmpty()) View.GONE else View.VISIBLE
        if (locations.isEmpty()) hidden.visibility = View.GONE
        if (locations.isEmpty()) showNote(getString(R.string.private_none)) else note.visibility = View.GONE
        val inflater = LayoutInflater.from(requireContext())
        for (location in locations) {
            val row = inflater.inflate(R.layout.item_private_location, rows, false)
            row.findViewById<CirclePreviewView>(R.id.private_preview).radiusM = location.radiusM
            row.findViewById<TextView>(R.id.private_title).text = location.name.ifEmpty { getString(R.string.private_unnamed) }
            row.findViewById<TextView>(R.id.private_meta).text =
                getString(R.string.private_row_meta, PrivateLocationEditor.radius(resources, location.radiusM))
            if (readOnly) {
                row.findViewById<View>(R.id.private_chevron).visibility = View.GONE
                row.isClickable = false
                row.background = null
            } else {
                row.setOnClickListener { edit(location.id) }
            }
            rows.addView(row)
        }
    }

    /** Only a line of context: the screen works without it, so a failure leaves it out. */
    private fun showHidden() {
        HoldMyTrackApi.hiddenTrackCount { result ->
            if (view == null) return@hiddenTrackCount
            result.onSuccess { count ->
                hidden.text = if (count == 0) {
                    getString(R.string.private_hidden_none)
                } else {
                    resources.getQuantityString(R.plurals.private_hidden, count, count)
                }
                hidden.visibility = View.VISIBLE
            }
        }
    }

    private fun showNote(text: String, failed: Boolean = false) {
        note.text = text
        note.setTextColor(requireContext().getColor(if (failed) R.color.hmt_danger else R.color.hmt_ink_secondary))
        note.visibility = View.VISIBLE
    }

    /** The map, with the editor on [id] — this screen gives way to it. */
    private fun edit(id: String) {
        MainActivity.editPrivateLocation(requireContext(), id)
        youTab?.pop()
    }
}
