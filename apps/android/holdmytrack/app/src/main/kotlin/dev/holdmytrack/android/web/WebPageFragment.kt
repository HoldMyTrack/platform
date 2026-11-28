package dev.holdmytrack.android.web

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.color.MaterialColors
import dev.holdmytrack.android.BuildConfig
import dev.holdmytrack.android.MainActivity
import dev.holdmytrack.android.R
import dev.holdmytrack.android.YouPage
import dev.holdmytrack.android.net.Session
import dev.holdmytrack.android.youTab
import java.io.File
import java.util.concurrent.Executors

/**
 * One of the web's own pages, shown in the app (root `docs/SPEC.md` FR-9.6): Activity graph &
 * trends, Settings and About, each a page of the You tab ([dev.holdmytrack.android.YouTabFragment])
 * with the bottom bar under it, and a new account's first-run Settings, full screen in
 * [WebPageActivity]. The server renders a page for the app when the request carries the `hmt_app`
 * cookie — no site header, footer or Back to map, and none of what the app keeps as screens of its
 * own — and this screen hands the WebView the session as the cookie a browser would hold.
 *
 * Where a link goes ([route]): the map (`/`, a link to a track on it) opens the native map;
 * the same page again (a pager, Week/Month, Shade by, a form's redirect back to it) and a form's
 * POST to the site stay here; anything else opens in a browser tab. The page follows the app's Theme with no help from
 * here: a WebView answers `prefers-color-scheme` from the screen's own light or dark theme.
 */
class WebPageFragment : Fragment(R.layout.fragment_web_page), YouPage {

    /** A page the app shows: its path, its title, and whether to read it again when it comes
     *  back to the front: the app returning, or its tab shown again ([onTabHidden]). */
    enum class Page(val path: String, val title: Int, val refreshOnReturn: Boolean) {
        PROFILE("/profile", R.string.you_graph_link, true),
        SETTINGS("/settings", R.string.settings_title, false),
        ABOUT("/about", R.string.menu_about, false),
    }

    private val page get() = Page.valueOf(requireArguments().getString(ARG_PAGE) ?: Page.ABOUT.name)
    private val onboarding get() = requireArguments().getBoolean(ARG_ONBOARDING, false)

    private lateinit var web: WebView
    private lateinit var progress: View
    private lateinit var error: View

    /** Set once [route] has sent the user elsewhere: a navigation can reach it twice. */
    private var leaving = false

    /** The last main-frame POST the page sent (a form: the avatar, Settings' save), noted on the
     *  WebView's network thread, since `onPageStarted` isn't told a navigation's method. */
    @Volatile
    private var posted: String? = null

    /** Whether the page on screen failed to load: the WebView's own error page is never shown. */
    private var failed = false

    /** Set when the screen went to the back, so its return can read the page again. */
    private var stopped = false

    /** The page's file input waiting for the photo picker's answer, which it must get once. */
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    /** Android's photo picker for Settings' avatar: no storage permission, only the image the
     *  user picks, made small first ([AvatarImage]) and handed to the page's file input. */
    private val pickImage = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val callback = fileCallback ?: return@registerForActivityResult
        fileCallback = null
        if (uri == null) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }
        val context = context?.applicationContext ?: return@registerForActivityResult callback.onReceiveValue(null)
        io.execute {
            val file = runCatching {
                AvatarImage.shrink(context, uri)?.let { File(context.cacheDir, AVATAR_FILE).apply { writeBytes(it) } }
            }.getOrNull()
            main.post {
                if (file == null) Toast.makeText(context, R.string.settings_avatar_unreadable, Toast.LENGTH_LONG).show()
                callback.onReceiveValue(file?.let { arrayOf(Uri.fromFile(it)) })
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.findViewById<MaterialToolbar>(R.id.page_bar).apply {
            // During onboarding the window's action bar names it.
            if (onboarding) visibility = View.GONE else setTitle(page.title)
        }
        web = view.findViewById(R.id.web_page)
        progress = view.findViewById(R.id.web_page_progress)
        error = view.findViewById(R.id.web_page_error)
        view.findViewById<View>(R.id.web_page_retry).setOnClickListener { load() }

        // The theme's background until the page paints, rather than a white flash in dark.
        web.setBackgroundColor(MaterialColors.getColor(web, android.R.attr.colorBackground))
        // The pages' own scripts: Settings' searchable pickers and avatar upload, Profile's taps.
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        // No content:// reads from a page: the avatar picker hands its file over itself.
        web.settings.allowContentAccess = false
        web.webViewClient = Client()
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                return true
            }
        }
        if (!Session.isSignedIn) signedOut() else load()
    }

    override fun onTabHidden(hidden: Boolean) {
        if (hidden) return
        if (!Session.isSignedIn) signedOut() else if (page.refreshOnReturn && !failed) web.reload()
    }

    /** No session: off the tab for the map's session check, or, during onboarding, the window closes. */
    private fun signedOut() {
        val tab = youTab
        if (tab != null) tab.leave() else activity?.finish()
    }

    override fun onStart() {
        super.onStart()
        if (stopped && page.refreshOnReturn && !failed) web.reload()
        stopped = false
    }

    override fun onStop() {
        stopped = true
        super.onStop()
    }

    override fun onDestroyView() {
        web.destroy()
        super.onDestroyView()
    }

    private fun load() {
        posted = null
        setCookies()
        failed = false
        error.visibility = View.GONE
        web.visibility = View.VISIBLE
        web.loadUrl(BuildConfig.API_BASE_URL + page.path)
    }

    /**
     * The session, the in-app marker and the app's language, as cookies on the API's origin, set
     * on every load so they're always the current account's. The WebView's cookie store is the
     * app's own, shared with no browser; `Session.clear` empties it on sign-out. The language
     * cookie is what the page falls back to when the account's Language is Automatic: the app's
     * own language, which a per-app language can make differ from the phone's.
     */
    private fun setCookies() {
        val secure = if (BuildConfig.API_BASE_URL.startsWith("https://")) "; Secure" else ""
        val cookies = CookieManager.getInstance()
        cookies.setCookie(BuildConfig.API_BASE_URL, "$SESSION_COOKIE=${Session.token}; Path=/; HttpOnly; SameSite=Lax$secure")
        cookies.setCookie(BuildConfig.API_BASE_URL, "$APP_COOKIE=android; Path=/; SameSite=Lax$secure")
        val lang = if (resources.configuration.locales[0].language == "ru") "ru" else "en"
        cookies.setCookie(BuildConfig.API_BASE_URL, "$LANG_COOKIE=$lang; Path=/; SameSite=Lax$secure")
        cookies.flush()
    }

    /** This page goes: off the You tab's stack, or, during onboarding, its window closes. */
    private fun close() {
        val tab = youTab
        if (tab != null) tab.pop() else activity?.finish()
    }

    /**
     * Acts on where a navigation to [uri] goes ([WebRoute]), reporting whether this screen took it
     * away from the WebView. Checked as a link is followed and again as a page starts, since a
     * form's redirect (Settings' first run, saved, goes on to `/`) isn't always offered as a link.
     * [post] is whether it is a form's POST ([posted]).
     */
    private fun route(uri: Uri, post: Boolean = false): Boolean {
        val base = BuildConfig.API_BASE_URL.toUri()
        val route = WebRoute.of(
            uri.scheme, uri.authority, uri.path, uri.getQueryParameter("track"), uri.getQueryParameter("day"),
            base.scheme, base.authority, page.path, leaving, onboarding, post,
        )
        when (route) {
            WebRoute.Route.Stay -> return false
            WebRoute.Route.Ignore -> {}
            WebRoute.Route.Outside -> openOutside(uri)
            // The session has ended, or the account isn't the map's yet: the app's own session
            // check, back on the map, knows what to do.
            WebRoute.Route.Close -> {
                leaving = true
                signedOut()
            }
            is WebRoute.Route.ViewOnMap -> {
                leaving = true
                MainActivity.viewOnMap(requireContext(), route.track, route.day)
                close()
            }
            WebRoute.Route.Onboarded -> {
                leaving = true
                (activity as? WebPageActivity)?.onboarded()
            }
        }
        return true
    }

    private fun openOutside(uri: Uri) {
        try {
            if (uri.scheme == "http" || uri.scheme == "https") {
                CustomTabsIntent.Builder().build().launchUrl(requireContext(), uri)
            } else {
                startActivity(Intent(Intent.ACTION_VIEW, uri))
            }
        } catch (_: ActivityNotFoundException) {
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            request.isForMainFrame && route(request.url)

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            if (request.isForMainFrame && request.method == "POST") posted = request.url.toString()
            return null
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            val post = url == posted
            posted = null
            if (route(url.toUri(), post)) {
                view.stopLoading()
                return
            }
            progress.visibility = View.VISIBLE
        }

        override fun onPageFinished(view: WebView, url: String) {
            progress.visibility = View.GONE
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
            if (!request.isForMainFrame) return
            posted = null
            failed = true
            progress.visibility = View.GONE
            web.visibility = View.INVISIBLE
            error.visibility = View.VISIBLE
        }
    }

    companion object {
        private const val ARG_PAGE = "page"
        private const val ARG_ONBOARDING = "onboarding"
        private const val AVATAR_FILE = "avatar.jpg"

        /** The server's session cookie (`sessionCookieName`), its in-app marker
         *  (`appCookieName`) and its language cookie (`i18n.CookieName`). */
        private const val SESSION_COOKIE = "holdmytrack_session"
        private const val APP_COOKIE = "hmt_app"
        private const val LANG_COOKIE = "hmt_lang"

        private val io = Executors.newSingleThreadExecutor()
        private val main = Handler(Looper.getMainLooper())

        /** [page] as a page of the You tab, or, [onboarding], as the first run's Settings. */
        fun of(page: Page, onboarding: Boolean = false) = WebPageFragment().apply {
            arguments = bundleOf(ARG_PAGE to page.name, ARG_ONBOARDING to onboarding)
        }
    }
}
