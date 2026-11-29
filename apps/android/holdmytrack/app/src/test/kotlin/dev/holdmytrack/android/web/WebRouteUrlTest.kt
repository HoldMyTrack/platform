package dev.holdmytrack.android.web

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [WebRoute.ofUrl]: a URL as the WebView hands it, read into the parts the shared rule takes
 * (`testdata/client-rules/web-page-route.json`, run in `ClientRulesTest`), as iOS's
 * `WebPageSession.route` reads one (`WebPageTests`).
 */
class WebRouteUrlTest {

    private fun route(url: String, page: String = "/profile", onboarding: Boolean = false, post: Boolean = false) =
        WebRoute.ofUrl(url, "http://localhost:8081", page, leaving = false, onboarding = onboarding, post = post)

    @Test
    fun `a link is read with its port, and its query and fragment play no part`() {
        assertEquals(WebRoute.Route.Stay, route("http://localhost:8081/profile?bucket=month&shade=distance"))
        assertEquals(WebRoute.Route.Stay, route("http://localhost:8081/profile#year-2026"))
        assertEquals(WebRoute.Route.Outside, route("http://localhost:8080/profile"))
        assertEquals(WebRoute.Route.Outside, route("https://localhost:8081/profile"))
    }

    @Test
    fun `an empty path is the map`() {
        assertEquals(WebRoute.Route.Close, route("http://localhost:8081"))
        assertEquals(WebRoute.Route.Onboarded, route("http://localhost:8081", page = "/settings", onboarding = true))
    }

    @Test
    fun `the site's other paths and a form's POST`() {
        assertEquals(WebRoute.Route.Close, route("http://localhost:8081/signin?next=%2Fprofile"))
        assertEquals(WebRoute.Route.Outside, route("http://localhost:8081/help"))
        assertEquals(WebRoute.Route.Stay, route("http://localhost:8081/settings/avatar", page = "/settings", post = true))
    }

    @Test
    fun `a link with no host, or one that doesn't parse, opens outside`() {
        assertEquals(WebRoute.Route.Outside, route("mailto:hello@holdmytrack.com"))
        assertEquals(WebRoute.Route.Outside, route("http://localhost:8081/a b"))
    }
}
