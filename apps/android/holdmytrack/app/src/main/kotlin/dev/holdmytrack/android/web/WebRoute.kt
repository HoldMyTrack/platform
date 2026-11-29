package dev.holdmytrack.android.web

import java.net.URI
import java.net.URISyntaxException

/**
 * Where a navigation in [WebPageFragment] goes, from the link's parts and the screen's state: the
 * decision half of its `route`, which acts on the answer. Both apps run
 * `testdata/client-rules/web-page-route.json`.
 */
object WebRoute {

    sealed interface Route {
        /** The page's own path, or a form's POST to its origin: the WebView loads it. */
        data object Stay : Route

        /** Another origin, or another page of the site: a browser tab, or the app for its scheme. */
        data object Outside : Route

        /** The screen is already leaving: nothing more is done. */
        data object Ignore : Route

        /** The sign-in pages, or the plain map: the screen closes and the map's session check acts. */
        data object Close : Route

        /** The first run's save reached the map: the session is read before the map opens. */
        data object Onboarded : Route
    }

    /**
     * The route for [url] as the WebView hands it over, read into its scheme, authority (host and
     * port, as written) and path against [base], the API's own URL; the query and fragment play
     * no part. A URL that doesn't parse goes [Route.Outside], as another origin's does.
     */
    fun ofUrl(url: String, base: String, page: String, leaving: Boolean, onboarding: Boolean, post: Boolean): Route {
        val link = parse(url) ?: return Route.Outside
        val api = parse(base)
        return of(link.scheme, link.authority, link.path, api?.scheme, api?.authority, page, leaving, onboarding, post)
    }

    private fun parse(url: String): URI? = try {
        URI(url)
    } catch (_: URISyntaxException) {
        null
    }

    /**
     * The route for a link of [scheme], [authority] and [path], against the API's [baseScheme] and
     * [baseAuthority], on the screen showing [page]. [leaving] is whether an earlier navigation already sent the user elsewhere; [post]
     * is whether the navigation is a form's POST, which stays, since the server answers it with
     * a page or a redirect that is routed in turn.
     */
    fun of(
        scheme: String?,
        authority: String?,
        path: String?,
        baseScheme: String?,
        baseAuthority: String?,
        page: String,
        leaving: Boolean,
        onboarding: Boolean,
        post: Boolean,
    ): Route {
        if (scheme != baseScheme || authority != baseAuthority) return Route.Outside
        val at = path.orEmpty().ifEmpty { "/" }
        if (at == page) return Route.Stay
        if (leaving) return Route.Ignore
        if (post) return Route.Stay
        return when (at) {
            "/signin", "/verify-pending" -> Route.Close
            "/" -> if (onboarding) Route.Onboarded else Route.Close
            else -> Route.Outside
        }
    }
}
