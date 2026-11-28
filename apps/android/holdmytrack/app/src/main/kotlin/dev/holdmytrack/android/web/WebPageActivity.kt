package dev.holdmytrack.android.web

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.net.HoldMyTrackApi
import dev.holdmytrack.android.net.Session

/**
 * A new account's first run: Settings ([WebPageFragment]) as the root of a new task, full screen
 * with no map or bottom bar behind it to go back to until it's saved, which goes on to the map.
 * The You tab shows the web's pages inside the tab instead.
 */
class WebPageActivity : AppCompatActivity() {

    /** Destroyed by a rotation, as against left by the user ([onboarded]'s save). */
    private var recreated = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Session.isSignedIn) {
            finish()
            return
        }
        setContentView(R.layout.activity_web_page)
        setTitle(R.string.settings_onboarding_title)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .add(R.id.web_page_host, WebPageFragment.of(WebPageFragment.Page.SETTINGS, onboarding = true))
                .commit()
        }
    }

    override fun onDestroy() {
        recreated = isChangingConfigurations
        super.onDestroy()
    }

    /** Settings saved: the map gates on Session.country, which only the server has heard about so
     *  far, so it's read before the map opens, from the application's context, since the answer
     *  can land after a rotation and the map starts a new task either way. After the user left,
     *  nothing opens. */
    fun onboarded() {
        HoldMyTrackApi.verifySession { result ->
            result.onSuccess { Session.update(it) }
            if (isDestroyed && !recreated) return@verifySession
            applicationContext.startActivity(
                Intent(applicationContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
            finish()
        }
    }

    companion object {
        fun openOnboarding(context: Context) {
            context.startActivity(
                Intent(context, WebPageActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
        }
    }
}
