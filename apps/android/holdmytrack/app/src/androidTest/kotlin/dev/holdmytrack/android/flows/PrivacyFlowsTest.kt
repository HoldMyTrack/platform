package dev.holdmytrack.android.flows

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.R
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The Private location editor end to end, as [MapFlowsTest] runs its flows: You › Privacy › Add
 * opens it on the map, a circle is saved with its name and radius, opens again from its row, and
 * is deleted there. One fresh account ([TestAccount]) serves the class.
 */
@RunWith(AndroidJUnit4::class)
class PrivacyFlowsTest {

    @Test
    fun aPrivateLocationIsAddedOnTheMapAndDeleted() {
        signIn(account)
        openPrivacy()
        retrying { still(id("privacy_add")).click() }
        need(id("private_editor"))
        retrying { need(id("private_editor_name")).text = NAME }
        // The keyboard down, so the slider and the map under the editor are in reach.
        if (device.wait(Until.hasObject(id("private_editor_name").focused(true)), SHORT_MS)) device.pressBack()
        // The slider at a fifth of its track: 50 m to 2 km in 10 m steps.
        val slider = boundsInApp(R.id.private_editor_slider)
        device.click(slider.left + slider.width() / 5, slider.centerY())
        // The circle's handle sits in the middle of the map left showing between the mode toggle
        // and the editor; a drag moves the circle.
        val top = need(id("mode_bar")).visibleBounds.bottom
        val bottom = still(id("private_editor")).visibleBounds.top
        val x = need(id("map_view")).visibleBounds.centerX()
        val y = (top + bottom) / 2
        device.drag(x, y, x + DRAG_PX, y + DRAG_PX, 30)
        retrying { still(id("private_editor_save").enabled(true)).click() }
        expect("Save closed the editor", device.wait(Until.gone(id("private_editor")), TIMEOUT_MS))
        val saved = account.privateLocations()
        expect("one saved: $saved", saved.size == 1)
        expect("named $NAME", saved[0]["name"]?.jsonPrimitive?.content == NAME)
        val radius = saved[0]["radius_m"]!!.jsonPrimitive.int
        expect("the slider's radius, in 10 m steps: $radius", radius > MIN_PICKED_M && radius % 10 == 0)

        openPrivacy()
        retrying { still(id("private_title").text(NAME)).click() }
        need(id("private_editor"))
        expect("nothing changed yet", !need(id("private_editor_save")).isEnabled)
        retrying { still(id("private_editor_delete")).click() }
        retrying { need(By.res("android", "button1")).click() }
        expect("Delete closed the editor", device.wait(Until.gone(id("private_editor")), TIMEOUT_MS))
        expect("deleted", waitUntil { account.privateLocations().isEmpty() })
    }

    /** You › Privacy, as a person gets there. */
    private fun openPrivacy() {
        tapUntil({ still(id("nav_you")) }) { device.hasObject(id("you_privacy")) }
        tapUntil({ still(id("you_privacy")) }) { device.hasObject(id("privacy_add")) }
    }

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val NAME = "Home"
        const val DRAG_PX = 60
        /** A fifth of the slider is about 440 m: past this, the tap moved it. */
        const val MIN_PICKED_M = 200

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
