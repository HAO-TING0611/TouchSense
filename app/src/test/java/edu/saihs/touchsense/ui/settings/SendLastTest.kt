package edu.saihs.touchsense.ui.settings

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the glove gets when the user taps + and - several times. */
class SendLastTest {
    private val edited = MutableStateFlow<Int?>(null)
    private val sent = mutableListOf<Int>()
    private val answers = Channel<Unit>()

    /** Runs [taps] while each sending waits for one of the [answers]; at the end the page shows the glove's own value again. */
    private fun test(taps: suspend () -> Unit) = runBlocking {
        val sending = launch { edited.sendLast(calmMs = 100) { sent += it; answers.receive() } }
        taps()
        delay(300)
        assertNull(edited.value)
        sending.cancel()
    }

    /** With a pause in which a waiting value reaches debounce, but is not sent yet. */
    private suspend fun tap(value: Int) { edited.value = value; delay(20) }

    @Test
    fun onlyTheLastOfSeveralTapsIsSent() {
        test { tap(51); tap(52); tap(53); answers.send(Unit) }
        assertEquals(listOf(53), sent)
    }

    @Test
    fun aTapDuringTheSendingIsSentAfterIt() {
        test { tap(51); delay(200); tap(52); answers.send(Unit); answers.send(Unit) }
        assertEquals(listOf(51, 52), sent)
    }

    @Test
    fun aTapThatWasTakenBackDuringTheSendingIsNotSent() {
        test { tap(51); delay(200); tap(52); tap(51); answers.send(Unit) }
        assertEquals(listOf(51), sent)
    }
}
