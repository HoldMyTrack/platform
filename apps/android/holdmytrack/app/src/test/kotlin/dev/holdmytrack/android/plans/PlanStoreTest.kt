package dev.holdmytrack.android.plans

import dev.holdmytrack.android.net.Plan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The plans kept on the phone to open without signal (`apps/docs/SPEC.md` FR-2.15). */
class PlanStoreTest {

    private val plan = Plan("a", "Appia Antica ride", "cycling", 24_600.5, listOf(listOf(doubleArrayOf(12.51, 41.857), doubleArrayOf(12.61, 41.7445))))

    @Test
    fun `plans and the pin come back as they went in`() {
        val kept = PlanStore.decode(PlanStore.encode(PlanStore.Kept(listOf(plan), "a"), "me@example.com"), "me@example.com")!!
        assertEquals("a", kept.pinned)
        val back = kept.plans.single()
        assertEquals(listOf(plan.id, plan.name, plan.trackType, plan.distanceMeters), listOf(back.id, back.name, back.trackType, back.distanceMeters))
        assertEquals(plan.route.map { line -> line.map { it.toList() } }, back.route.map { line -> line.map { it.toList() } })
    }

    @Test
    fun `another account's file, none, or one that doesn't read is nothing kept`() {
        val text = PlanStore.encode(PlanStore.Kept(listOf(plan), null), "me@example.com")
        assertNull(PlanStore.decode(text, "you@example.com"))
        assertNull(PlanStore.decode(null, "me@example.com"))
        assertNull(PlanStore.decode("{\"account\":\"me@example.com\"", "me@example.com"))
    }
}
