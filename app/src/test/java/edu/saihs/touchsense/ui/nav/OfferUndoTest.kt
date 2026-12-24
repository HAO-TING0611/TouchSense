package edu.saihs.touchsense.ui.nav

import androidx.compose.material3.SnackbarHostState
import edu.saihs.touchsense.ui.settings.DeviceViewModel.Undoable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class OfferUndoTest {
    @Test
    fun undoBringsBackWhatWasDeletedLast() = runBlocking {
        val back = mutableListOf<String>()
        val deletions = MutableSharedFlow<Undoable>(extraBufferCapacity = 4)
        val snackbar = SnackbarHostState()
        val showing = launch { snackbar.offerUndo(deletions) { "" } }
        suspend fun settle() = repeat(20) { yield() }
        settle()
        for (name in listOf("first", "second")) {
            deletions.emit(Undoable(0) { back += name })
            settle()
        }
        snackbar.currentSnackbarData!!.performAction()
        settle()
        assertEquals(listOf("second"), back)
        assertEquals(null, snackbar.currentSnackbarData)
        showing.cancel()
    }
}
