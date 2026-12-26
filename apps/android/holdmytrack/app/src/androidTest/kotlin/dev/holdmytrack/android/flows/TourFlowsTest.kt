package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.R
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The tour, its offer and the first-time cards (`apps/docs/SPEC.md` FR-2.12), end to end as
 * [MapFlowsTest] runs its flows, from a phone that has shown none of them.
 */
@RunWith(AndroidJUnit4::class)
class TourFlowsTest {

    /** The demo gets the tour unasked: every step to Done, which puts the Tracks tab and Normal
     *  back; Take a tour on the You tab starts it again, and Skip ends it. */
    @Test
    fun theDemoTakesTheWholeTourAndCanTakeItAgain() {
        signInDemo(tourSeen = false)
        expect("the demo's tour starts by itself", device.wait(Until.hasObject(id("tour_progress")), TIMEOUT_MS))
        val steps = steps()
        expect("starts at its first step", progress() == 1)
        val sync = context.getString(R.string.tour_sync_title)
        var sawSync = false
        var sawYou = false
        for (step in 2..steps) {
            next(step)
            if (title() == sync) {
                sawSync = true
                expect("Sync's step is on the Library tab", need(id("nav_library")).isSelected)
                expect("with its sheet open", device.hasObject(id("sync_list")))
            }
            if (title() == context.getString(R.string.tour_you_title)) {
                sawYou = true
                expect("the You step shows Plans", device.wait(Until.hasObject(id("you_plans")), SHORT_MS))
                expect("and Privacy", device.hasObject(id("you_privacy")))
                expect("and no Notifications for the demo", !device.hasObject(id("you_notifications")))
            }
        }
        expect("a step for Sync", sawSync)
        expect("a step for the You tab's rows", sawYou)
        expect("the last step is on the You tab", device.hasObject(id("you_tour")))
        retrying { still(id("tour_next")).click() }
        expect("the tour ends", device.wait(Until.gone(id("tour_progress")), SHORT_MS))
        expect("the Tracks tab comes back", waitUntil { need(id("nav_tracks")).isSelected })
        expect("Normal comes back", need(id("mode_normal")).isChecked)

        // Taken again from the You tab, with Library left on Sync.
        tapUntil({ still(id("nav_library")) }) { device.hasObject(id("library_sync")) }
        tapUntil({ still(id("library_sync")) }) { device.hasObject(id("sync_list")) }
        openYou()
        scrollTo(id("you_tour"))
        tapUntil({ still(id("you_tour")) }) { device.hasObject(id("tour_progress")) }
        expect("from its first step", progress() == 1)
        var step = 1
        while (title() != sync) {
            if (step == steps) fail("no step for Sync")
            next(++step)
        }
        expect("Sync's step is on the sheet", device.hasObject(id("sync_list")))
        retrying { still(id("tour_skip")).click() }
        expect("Skip ends it", device.wait(Until.gone(id("tour_progress")), SHORT_MS))
        expect("Skip puts the user back where the tour started", waitUntil { need(id("nav_you")).isSelected })
    }

    /** An account with tracks is offered the tour; Not now declines it, and Fog and the Trips tab
     *  each earn their card once. */
    @Test
    fun anAccountIsOfferedTheTourAndEarnsEachCardOnce() {
        signIn(account, tourSeen = false)
        val offer = context.getString(R.string.tour_offer_title)
        expect("the offer", device.wait(Until.hasObject(id("tour_title").text(offer)), TIMEOUT_MS))
        // A pick meanwhile leaves the offer up until it's answered.
        retrying { still(id("mode_fog")).click() }
        expect("the offer stays", device.wait(Until.hasObject(id("tour_title").text(offer)), SHORT_MS))
        retrying { still(id("tour_skip")).click() }
        expect("Not now declines it", device.wait(Until.gone(id("tour_title")), SHORT_MS))

        tapUntil({ still(id("mode_normal")) }) { need(id("mode_normal")).isChecked }
        retrying { still(id("mode_fog")).click() }
        expect("Fog's card", device.wait(Until.hasObject(id("tour_title").text(context.getString(R.string.tour_fog_title))), SHORT_MS))
        retrying { still(id("tour_next")).click() }
        expect("the card closes", device.wait(Until.gone(id("tour_title")), SHORT_MS))
        tapUntil({ still(id("mode_normal")) }) { need(id("mode_normal")).isChecked }
        retrying { still(id("mode_fog")).click() }
        expect("a card shows once", !device.wait(Until.hasObject(id("tour_title")), CARD_GONE_MS))
        tapUntil({ still(id("mode_normal")) }) { need(id("mode_normal")).isChecked }

        retrying { still(id("nav_trips")).click() }
        expect("the Trips card", device.wait(Until.hasObject(id("tour_title").text(context.getString(R.string.tour_trips_title))), SHORT_MS))
        // A tap outside a card closes it and reaches the app.
        retrying { need(id("nav_tracks")).click() }
        expect("the card closes", device.wait(Until.gone(id("tour_title")), SHORT_MS))
        expect("the tap reached the app", waitUntil { need(id("nav_tracks")).isSelected })
    }

    private fun title(): String = need(id("tour_title")).text

    /** The step the card shows, from its "3 of 15". */
    private fun progress(): Int = need(id("tour_progress")).text.substringBefore(' ').toInt()

    private fun steps(): Int = need(id("tour_progress")).text.substringAfterLast(' ').toInt()

    /** Next, until the card shows [step]. */
    private fun next(step: Int) {
        tapUntil({ still(id("tour_next")) }) { device.findObject(id("tour_progress"))?.text?.startsWith("$step ") == true }
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        /** How long a card that isn't coming is waited for. */
        const val CARD_GONE_MS = 2_000L

        lateinit var account: TestAccount

        @BeforeClass
        @JvmStatic
        fun createAccount() {
            prepareDevice()
            account = TestAccount.create()
        }

        @AfterClass
        @JvmStatic
        fun deleteAccount() {
            restoreDevice()
            if (::account.isInitialized) account.delete()
        }
    }
}
