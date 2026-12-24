package dev.holdmytrack.android.panel

import dev.holdmytrack.android.net.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Tracks panel's rules (`apps/docs/SPEC.md` FR-2.7). */
class PanelStateTest {

    private fun track(id: String, type: String = "walking", meters: Double? = 1000.0, pending: Boolean = false) =
        Track(
            id = id,
            startedLocal = "2026-09-24T08:00:00",
            trackType = type,
            name = null,
            distanceMeters = meters,
            movingSeconds = 600,
            description = null,
            bbox = listOf(0.0, 0.0, 1.0, 1.0),
            pending = pending,
            edited = false,
        )

    private val walk = track("a", "walking", 1200.0)
    private val run = track("b", "running", 10400.0)
    private val ride = track("c", "cycling", 21000.0)

    private fun state(vararg tracks: Track) = PanelState().apply { setTracks(tracks.toList()) }

    @Test
    fun `unfiltered, the map keeps what Type and Distance take out, not Hidden or Pending`() {
        val pending = track("d", pending = true)
        val s = state(walk, run, ride, pending)
        s.toggleType("running")
        s.setDistanceFilter(DistanceRange(0.0, 15000.0))
        s.focus("a")
        s.toggleTargetVisibility()
        assertEquals(setOf("a", "b", "c", "d"), s.mapHidden(filtered = true))
        assertEquals(setOf("a", "d"), s.mapHidden(filtered = false))
        assertEquals(s.mapHidden(filtered = true), s.mapHidden)
    }

    @Test
    fun `the toolbar acts on the checked group, else the selected row`() {
        val s = state(walk, run, ride)
        assertEquals(emptySet<String>(), s.targetIds)
        s.focus("b")
        assertEquals(setOf("b"), s.targetIds)
        s.toggleChecked("a")
        assertEquals(setOf("a", "b"), s.targetIds)
        s.toggleChecked("b")
        assertEquals(setOf("a"), s.targetIds)
    }

    @Test
    fun `check all and invert only reach the listed rows`() {
        val s = state(walk, run, ride)
        s.toggleType("cycling")
        s.checkAll()
        assertEquals(setOf("a", "b"), s.checked)
        s.toggleChecked("a")
        s.invertChecked()
        assertEquals(setOf("a"), s.checked)
    }

    @Test
    fun `show and hide makes the whole target one state`() {
        val s = state(walk, run)
        s.toggleChecked("a")
        s.toggleTargetVisibility()
        assertEquals(setOf("a"), s.hidden)
        s.toggleChecked("b")
        s.toggleTargetVisibility()
        assertEquals(emptySet<String>(), s.hidden)
        s.toggleTargetVisibility()
        assertEquals(setOf("a", "b"), s.hidden)
    }

    @Test
    fun `the map hides filtered-out, hidden and pending tracks`() {
        val pending = track("e", pending = true)
        val s = state(walk, run, ride, pending)
        s.toggleType("cycling")
        s.focus("a")
        s.toggleTargetVisibility()
        assertEquals(setOf("a", "c", "e"), s.mapHidden)
        assertEquals(listOf("a", "b", "e"), s.listed.map { it.id })
    }

    @Test
    fun `targets filtered out of the list disable the toolbar`() {
        val s = state(walk, ride)
        s.focus("c")
        s.toggleType("cycling")
        assertEquals(setOf("c"), s.targetIds)
        assertTrue(s.targets.isEmpty())
    }

    @Test
    fun `a new range clears everything built against the old one`() {
        val s = state(walk, run)
        s.toggleChecked("a")
        s.focus("b")
        s.toggleTargetVisibility()
        s.toggleType("running")
        s.setDistanceFilter(DistanceRange(0.0, 2000.0))
        s.startOver()
        assertTrue(s.checked.isEmpty() && s.hidden.isEmpty() && s.excludedTypes.isEmpty())
        assertNull(s.focused)
        assertNull(s.distanceFilter)
    }

    @Test
    fun `a refreshed list keeps what still exists`() {
        val s = state(walk, run)
        s.focus("b")
        s.setTracks(listOf(walk))
        assertNull(s.focused)
        s.setTracks(listOf(walk, run))
        s.toggleChecked("a")
        s.toggleChecked("b")
        s.setTracks(listOf(walk))
        assertEquals(setOf("a"), s.checked)
    }

    @Test
    fun `the first check starts selecting, bringing the selected one into the group`() {
        val s = state(walk, run)
        s.focus("a")
        assertTrue(s.toggleChecked("b"))
        assertTrue(s.selecting)
        assertNull(s.focused)
        assertEquals(setOf("a", "b"), s.checked)
        assertEquals(setOf("a", "b"), s.highlighted)
    }

    @Test
    fun `unchecking the last one ends selecting`() {
        val s = state(walk, run)
        s.toggleChecked("a")
        assertFalse(s.toggleChecked("a"))
        assertFalse(s.selecting)
        assertEquals(emptySet<String>(), s.highlighted)
    }

    @Test
    fun `selecting one track ends selecting`() {
        val s = state(walk, run)
        s.toggleChecked("a")
        s.focus("b")
        assertFalse(s.selecting)
        assertEquals(setOf("b"), s.highlighted)
    }

    @Test
    fun `a new range ends selecting`() {
        val s = state(walk)
        s.toggleChecked("a")
        s.startOver()
        assertFalse(s.selecting)
    }

    @Test
    fun `an empty list blames the filters only when one is set`() {
        assertFalse(PanelRules.emptyListFiltered(hasActiveFilters = false, datesSet = false))
        assertTrue(PanelRules.emptyListFiltered(hasActiveFilters = true, datesSet = false))
        assertTrue(PanelRules.emptyListFiltered(hasActiveFilters = false, datesSet = true))
    }

    @Test
    fun `a recreation keeps the selection, the group, Hidden and the filters, pruned by the next list`() {
        val before = state(walk, run, ride)
        before.toggleChecked("a")
        before.toggleChecked("c")
        before.toggleTargetVisibility()
        before.toggleType("running")
        before.setDistanceFilter(DistanceRange(0.0, 25000.0))

        val after = PanelState().apply { restore(before.save()) }
        after.setTracks(listOf(walk, run))
        assertEquals(setOf("a"), after.checked)
        assertEquals(setOf("a"), after.hidden)
        assertEquals(setOf("running"), after.excludedTypes)
        assertEquals(DistanceRange(0.0, 25000.0), after.distanceFilter)

        val focused = state(walk, run).apply { focus("b") }
        val restored = PanelState().apply { restore(focused.save()) }
        restored.setTracks(listOf(walk, run))
        assertEquals("b", restored.focused)
        assertEquals(setOf("b"), restored.targetIds)
    }

    @Test
    fun `a failed list drops a restored group and selection with no rows, and keeps Hidden`() {
        val before = state(walk, run).apply {
            toggleChecked("a")
            toggleTargetVisibility()
        }
        val after = PanelState().apply { restore(before.save()) }
        after.listFailed()
        assertFalse(after.selecting)
        assertEquals(emptySet<String>(), after.targetIds)
        assertEquals(setOf("a"), after.hidden)

        val loaded = state(walk, run).apply { toggleChecked("b") }
        loaded.listFailed()
        assertEquals(setOf("b"), loaded.checked)
    }

    @Test
    fun `a saved Checked or Hidden set past the cap is left out, the rest kept`() {
        val many = (0..PanelState.Saved.MAX_SAVED_IDS).mapTo(HashSet()) { "t$it" }
        val saved = PanelState.Saved(many, "t1", setOf("t2"), setOf("running"), DistanceRange(0.0, 5000.0)).capped()
        assertEquals(emptySet<String>(), saved.checked)
        assertEquals(setOf("t2"), saved.hidden)
        assertEquals("t1", saved.focused)
        assertEquals(DistanceRange(0.0, 5000.0), saved.distanceFilter)
        val atCap = many.drop(1).toSet()
        assertEquals(atCap, PanelState.Saved(emptySet(), null, atCap, emptySet(), null).capped().hidden)
    }

    @Test
    fun `a saved state reads back only with the panel's values, and a band only with both ends`() {
        assertNull(PanelState.Saved.of(null, "a", listOf("b"), null, 0.0, 1.0))
        assertEquals(
            PanelState.Saved(setOf("a"), "b", emptySet(), emptySet(), null),
            PanelState.Saved.of(listOf("a"), "b", null, null, 0.0, null),
        )
        assertEquals(
            PanelState.Saved(emptySet(), null, setOf("c"), setOf("running"), DistanceRange(10.0, 20.0)),
            PanelState.Saved.of(emptyList(), null, listOf("c"), listOf("running"), 10.0, 20.0),
        )
    }
}
