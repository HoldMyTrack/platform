package dev.holdmytrack.android.map

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StyleMetadataTest {

    @Test
    fun aStyleFromAnotherBuildThanTheFetchedDocumentIsStale() {
        assertTrue(StyleMetadata.isStale("old", "new", fetched = true, reloaded = false))
        assertFalse(StyleMetadata.isStale("new", "new", fetched = true, reloaded = false))
    }

    @Test
    fun noDocumentOrAKeptOneWaitsForTheFetch() {
        assertFalse(StyleMetadata.isStale("new", null, fetched = false, reloaded = false))
        assertFalse(StyleMetadata.isStale("new", "old", fetched = false, reloaded = false))
    }

    @Test
    fun aReloadedStyleIsNotLoadedAgain() {
        assertFalse(StyleMetadata.isStale("old", "new", fetched = true, reloaded = true))
    }
}
