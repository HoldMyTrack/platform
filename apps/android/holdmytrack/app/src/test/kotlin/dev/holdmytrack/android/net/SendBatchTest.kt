package dev.holdmytrack.android.net

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** When a batch's end is heard without being told: its last request said it. */
class SendBatchTest {
    private val told = mutableListOf<Boolean>()
    private var heard = 0

    private fun batch() = SendBatch(SendBatch.Kind.UPLOAD, tell = { _, done -> told += done }, ending = CoroutineScope(Dispatchers.Unconfined))

    @After
    fun unhook() {
        SendBatch.onEnded = {}
    }

    @Test
    fun `a batch the server knows ended is heard at once`() = runBlocking {
        SendBatch.onEnded = { heard++ }
        for (status in listOf(200, 202, 422)) {
            val batch = batch()
            batch.sending {
                batch.part(remaining = 0)
                batch.answered(status)
            }
        }
        assertEquals(3, heard)
        assertEquals(emptyList<Boolean>(), told)
    }

    @Test
    fun `a batch that asked nothing isn't heard`() = runBlocking {
        SendBatch.onEnded = { heard++ }
        batch().sending { }
        assertEquals(0, heard)
    }
}
