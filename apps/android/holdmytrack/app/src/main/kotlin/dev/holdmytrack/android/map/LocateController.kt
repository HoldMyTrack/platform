package dev.holdmytrack.android.map

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import dev.holdmytrack.android.R
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style

/**
 * Find my location: MapLibre's position dot and tracking camera, which flies to the first fix and
 * follows until the user pans, like the web's geolocate control. Activated on the first tap, so a
 * user who never asks is never located. Approximate location is enough, so either grant counts.
 * On the Tracks tab while recording it is the follow toggle instead ([setToggle]).
 *
 * Create it as a field of [fragment], so its permission request is registered before the fragment starts.
 */
class LocateController(
    private val fragment: Fragment,
    private val map: () -> MapLibreMap?,
    private val style: () -> Style?,
    /** The camera is about to follow the user: a move the opening view leaves alone. */
    private val onMoved: () -> Unit,
    /** A tap while it's the follow toggle: the camera follows the recording again. */
    private val onFollow: () -> Unit,
) {
    private lateinit var button: MaterialButton

    /** Whether it's the follow toggle ([dev.holdmytrack.android.recording.FollowRules.locateIsToggle]). */
    private var toggle = false

    private val permissionLauncher = fragment.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (granted()) {
            show()
        } else {
            Toast.makeText(fragment.requireContext(), R.string.locate_needs_location, Toast.LENGTH_LONG).show()
        }
    }

    fun bind(root: View) {
        button = root.findViewById(R.id.locate_button)
        button.setOnClickListener { onTap() }
    }

    /** Whether it's the follow toggle, [toggle], and whether the camera follows, [following]:
     *  a filled dot while it does, the plain icon otherwise. */
    fun setToggle(toggle: Boolean, following: Boolean) {
        this.toggle = toggle
        val on = toggle && following
        button.setIconResource(if (on) R.drawable.ic_locate_following else R.drawable.ic_locate_fixed)
        val context = button.context
        button.contentDescription = context.getString(if (toggle) R.string.locate_follow_button else R.string.locate_button)
        ViewCompat.setStateDescription(button, if (toggle) context.getString(if (on) R.string.locate_following else R.string.locate_free) else null)
    }

    private fun onTap() {
        if (toggle) return onFollow()
        if (granted()) {
            show()
        } else {
            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    private fun granted(): Boolean {
        val context = fragment.requireContext()
        return listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    @SuppressLint("MissingPermission") // Only reached once granted() holds.
    private fun show() {
        val instance = map() ?: return
        val loaded = style() ?: return
        val location = instance.locationComponent
        if (!location.isLocationComponentActivated) {
            location.activateLocationComponent(LocationComponentActivationOptions.Builder(fragment.requireContext(), loaded).build())
        }
        location.isLocationComponentEnabled = true
        onMoved()
        location.setCameraMode(CameraMode.TRACKING, FLY_DURATION_MS, maxOf(instance.cameraPosition.zoom, LOCATE_ZOOM), null, null, null)
    }

    private companion object {
        /** The minimum zoom: neighbourhood level. A closer zoom is kept. */
        const val LOCATE_ZOOM = 14.0
        const val FLY_DURATION_MS = 900L
    }
}
