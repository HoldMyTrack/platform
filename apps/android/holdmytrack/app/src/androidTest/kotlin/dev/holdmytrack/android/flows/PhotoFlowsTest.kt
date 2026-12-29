package dev.holdmytrack.android.flows

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Until
import dev.holdmytrack.android.R
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Photos end to end, as [MapFlowsTest] runs its flows: a demo Trip's photo opened from its marker
 * and full size, and a photo added to a track on a fresh account ([TestAccount]) through Edit.
 */
@RunWith(AndroidJUnit4::class)
class PhotoFlowsTest {

    /** The Trip's photos come as markers once the camera is on it; a group zooms in to split, a
     *  single photo opens its popup, Full size opens the viewer, and closing each goes back a step. */
    @Test
    fun aTripsPhotoOpensFromItsMarkerAndFullSize() {
        signInDemo()
        openTrips()
        expandSheet()
        scrollTo(id("trip_name").text(DEMO_TRIP))
        tapUntil({ still(id("trip_name").text(DEMO_TRIP)) }) { device.hasObject(id("trips_stats")) }
        // The sheet down, so the map and its markers are in view.
        val collapse = { device.hasObject(id("panel_handle").descStartsWith("Expand")) }
        if (!collapse()) tapUntil({ still(id("panel_handle")) }, collapse)

        expect("the Trip's markers", device.wait(Until.hasObject(markers()), TIMEOUT_MS))
        for (attempt in 1..MARKER_TAPS) {
            if (device.hasObject(id("photo_popup"))) break
            retrying { device.findObject(markers())?.children?.firstOrNull()?.click() }
            device.wait(Until.hasObject(id("photo_popup")), MARKER_WAIT_MS)
        }
        need(id("photo_popup"))

        tapUntil({ still(id("photo_popup_full")) }) { device.hasObject(id("photo_viewer_image")) }
        retrying { still(id("photo_viewer_zoom_in")).click() }
        expect("zoomed in, Fit is offered", waitUntil { need(id("photo_viewer_fit")).isEnabled })
        tapUntil({ still(id("photo_viewer_close")) }) { !device.hasObject(id("photo_viewer_image")) }
        expect("closing the viewer leaves the popup", device.wait(Until.hasObject(id("photo_popup")), TIMEOUT_MS))
        tapUntil({ still(id("photo_popup_close")) }) { !device.hasObject(id("photo_popup")) }
    }

    /** A photo picked for the track in the Edit window: placed by the server or by hand,
     *  captioned, saved, listed when Edit opens again, then deleted through Save. */
    @Test
    fun aPhotoAddedThroughSaveSurvivesAReload() {
        val account = TestAccount.create(tracks = false)
        var photo: Uri? = null
        try {
            account.add(SAMPLE, account.sample(SAMPLE))
            photo = savePhoto()
            signIn(account)
            openPhotos()
            expect("Add photos waits for the track", waitUntil { need(id("photos_add")).isEnabled })
            tapUntil({ still(id("photos_add")) }) { device.hasObject(By.pkg(PICKER)) }
            // The system's picker: the newest photo is the one saved above.
            pickNewestPhoto()
            expect("back from the picker", device.wait(Until.gone(By.pkg(PICKER)), TIMEOUT_MS))

            // Placed by the server, or waiting for its place on the track: the slider's middle.
            expect("placed or waiting", waitUntil { device.hasObject(id("photo_row_title")) || device.hasObject(id("photos_waiting")) })
            if (device.hasObject(id("photos_waiting"))) {
                scrollFields(id("photos_waiting_place"))
                val slider = boundsInApp(R.id.photos_waiting_slider)
                device.click(slider.centerX(), slider.centerY())
                retrying { still(id("photos_waiting_place")).click() }
            }
            scrollFields(id("photo_row_title"))
            scrollFields(id("photo_row_edit"))
            tapUntil({ still(id("photo_row_edit")) }) { device.hasObject(id("photo_row_caption")) }
            scrollFields(id("photo_row_caption"))
            retrying { need(id("photo_row_caption")).text = CAPTION }
            // Another section opens without the keyboard, and the caption waits.
            retrying { still(id("photo_row_caption")).click() }
            expect("the keyboard up", waitUntil(SHORT_MS) { keyboardShown() })
            still(id("edit_head_route")).click()
            expect("the keyboard goes with the photos", waitUntil(SHORT_MS) { !keyboardShown() })
            tapUntil({ still(id("edit_head_photos")) }) { device.hasObject(id("photos_add")) }
            retrying { still(id("edit_save")).click() }
            expect("Save closes the window", device.wait(Until.gone(id("edit_window")), TIMEOUT_MS))
            val track = account.ids.single()
            expect("the caption saved", waitUntil { account.photoCaptions(track) == listOf(CAPTION) })

            // Open again: the saved photo is listed.
            openPhotos()
            scrollFields(By.text(CAPTION))

            // Deleted through Save: gone from the account.
            scrollFields(id("photo_row_delete"))
            tapUntil({ still(id("photo_row_delete")) }) { device.hasObject(id("photo_row_undo")) }
            retrying { still(id("edit_save")).click() }
            expect("Save closes the window", device.wait(Until.gone(id("edit_window")), TIMEOUT_MS))
            expect("the photo deleted", waitUntil { account.photoCaptions(track).isEmpty() })
        } finally {
            photo?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            account.delete()
        }
    }

    /** The newest photo picked, then Done until the picker closes. The picker's bar sits in a
     *  window UI Automator's search skips, so Done is found in the dumped window tree; a tap while
     *  the grid settles, or while the bar slides in, is lost. */
    private fun pickNewestPhoto() {
        tapUntil({ need(By.pkg(PICKER).descStartsWith("Photo taken")) }) { pickerBounds("text=\"Done\"") != null }
        // A dump taken while the bar redraws misses Done, so it's read again; each tap goes only
        // while the picker is up, since one into a closing picker would reach the app under it.
        val open = { device.hasObject(By.pkg(PICKER)) }
        for (attempt in 1..3) {
            var done: Rect? = null
            waitUntil(SHORT_MS) { !open() || pickerBounds("text=\"Done\"").also { done = it } != null }
            val at = done?.takeIf { open() } ?: return
            device.click(at.centerX(), at.centerY())
            if (device.wait(Until.gone(By.pkg(PICKER)), SHORT_MS)) return
        }
    }

    /** Where the picker's node with [attribute] is on screen, from the dumped window tree. */
    private fun pickerBounds(attribute: String): Rect? {
        val tree = java.io.ByteArrayOutputStream().also { device.dumpWindowHierarchy(it) }.toString()
        val node = Regex("""<node [^>]*${Regex.escape(attribute)}[^>]*package="com\.google\.android\.photopicker"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"""")
        val (left, top, right, bottom) = node.find(tree)?.groupValues?.drop(1)?.map(String::toInt) ?: return null
        return Rect(left, top, right, bottom)
    }

    /** Edit on the only track, its photos in sight. */
    private fun openPhotos() {
        if (!device.hasObject(id("track_actions"))) {
            expandSheet()
            tapUntil({ need(id("track_text")) }) { device.hasObject(id("track_actions")) }
        }
        tapUntil({ still(id("panel_edit")) }) { device.hasObject(id("edit_window")) }
        tapUntil({ still(id("edit_head_photos")) }) { device.hasObject(id("photos_add")) }
    }

    /** Scrolls the Edit window's fields until [selector] is in sight. */
    private fun scrollFields(selector: BySelector) {
        repeat(SCROLLS) {
            if (device.hasObject(selector)) return
            val fields = still(id("edit_photos_scroll")).visibleBounds
            device.swipe(fields.centerX(), fields.bottom - fields.height() / 8, fields.centerX(), fields.top + fields.height() / 8, SCROLL_STEPS)
            device.waitForIdle()
        }
        need(selector)
    }

    /** A plain JPEG in Pictures, the newest photo the picker lists. */
    private fun savePhoto(): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "flows-${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/HoldMyTrackFlows")
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!
        val image = Bitmap.createBitmap(PHOTO_W, PHOTO_H, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0x3a, 0x7d, 0x5c)) }
        context.contentResolver.openOutputStream(uri)!!.use { image.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return uri
    }

    /** The layer the markers sit in, once it holds one. */
    private fun markers() = id("photo_markers").hasChild(By.clickable(true))

    @Before
    fun wake() = wakeDevice()

    private companion object {
        const val SAMPLE = "west-side.gpx"
        const val CAPTION = "From Android"
        const val PHOTO_W = 640
        const val SCROLLS = 6
        const val SCROLL_STEPS = 30
        const val PHOTO_H = 480
        /** The system's photo picker, by the module that ships it. */
        val PICKER: Pattern = Pattern.compile("com\\.(google\\.)?android\\.(providers\\.media\\.module|photopicker)")

        /** The demo's Trip with photos. */
        const val DEMO_TRIP = "Greater Cleveland trails"
        /** Taps on the first marker: each group tap zooms in until one photo is under it. */
        const val MARKER_TAPS = 6
        const val MARKER_WAIT_MS = 2_000L

        @BeforeClass
        @JvmStatic
        fun prepare() = prepareDevice()

        @AfterClass
        @JvmStatic
        fun restore() = restoreDevice()
    }
}
