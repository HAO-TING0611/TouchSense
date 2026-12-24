package edu.saihs.touchsense.ui.home

import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.ui.glove.GloveState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeStateTest {
    @Test
    fun anOldStateOfTheGloveDoesNotCount() = runBlocking {
        val glove = MutableStateFlow(GloveState(ConnectionState.Disconnected))      // from the last time a page was open
        val connection = MutableStateFlow<ConnectionState>(ConnectionState.Connected)
        val alerts = MutableStateFlow(HomeUiState(count = 1, loaded = true))
        val shown = mutableListOf<HomeUiState>()
        val showing = launch { homeState(glove, connection, alerts).collect { shown += it } }
        suspend fun settle() = repeat(20) { yield() }
        settle()
        assertEquals(emptyList<HomeUiState>(), shown)
        glove.value = GloveState(ConnectionState.Connected, signalBars = 3)
        settle()
        assertEquals(listOf(HomeUiState(glove.value, count = 1, loaded = true)), shown)

        // The link breaks: its pause comes with the glove's state, a moment after the connection.
        connection.value = ConnectionState.Connecting
        settle()
        assertEquals(1, shown.size)
        glove.value = GloveState(ConnectionState.Connecting, pausing = true)
        settle()
        assertEquals(glove.value, shown.last().glove)
        showing.cancel()
    }
}
