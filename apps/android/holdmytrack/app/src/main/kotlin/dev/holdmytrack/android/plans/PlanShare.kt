package dev.holdmytrack.android.plans

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import dev.holdmytrack.android.R
import dev.holdmytrack.android.UploadActivity
import dev.holdmytrack.android.net.FailureText
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Plan
import dev.holdmytrack.android.panel.TrackTypes
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Hands a plan to another app (`panel/OpenPlanSheet`): its GPX, from the server since only it has
 *  every point of the drawing, or directions to its start or through a few of its points, from what the phone keeps. */
class PlanShare(private val fragment: Fragment) {
    /** A GPX is on its way: a second tap waits for it. */
    private var busy = false

    fun gpx(plan: Plan) {
        if (busy) return
        val context = fragment.context?.applicationContext ?: return
        busy = true
        Toast.makeText(context, R.string.library_downloading, Toast.LENGTH_SHORT).show()
        fragment.lifecycleScope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    HoldMyTrackApi.downloadPlanGpx(plan.id, PlanStore.newShareFolder(PlanStore.shareDir(context), System.currentTimeMillis()))
                }
                // Left meanwhile, it waits: a chooser opened from the background is blocked.
                fragment.lifecycle.withStarted { offer(FileProvider.getUriForFile(context, "${context.packageName}.files", file)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = FailureText.of(e, context.getString(R.string.something_went_wrong), context.getString(R.string.network_error))
                Toast.makeText(context, reason, Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    private fun offer(uri: Uri) {
        val context = fragment.requireContext()
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/gpx+xml")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        // Upload takes a GPX too, and would make the plan a track.
        val chooser = Intent.createChooser(send, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, UploadActivity::class.java)))
        fragment.startActivity(chooser)
    }

    fun googleMapsToStart(plan: Plan) = open(PlanRules.startGoogleUrl(plan.route))

    fun googleMaps(plan: Plan) =
        open(PlanRules.googleUrl(PlanRules.waypoints(plan.route), PlanRules.travelMode(TrackTypes.kind(plan.trackType))))

    private fun open(url: String?) {
        if (url == null) return
        try {
            fragment.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(fragment.requireContext(), R.string.plan_open_no_app, Toast.LENGTH_LONG).show()
        }
    }
}
