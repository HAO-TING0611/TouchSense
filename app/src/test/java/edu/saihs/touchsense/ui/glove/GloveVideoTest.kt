package edu.saihs.touchsense.ui.glove

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GloveVideoTest {
    private val s = 1_000_000_000L

    @Test
    fun saysHowOldThePictureIs() {
        assertEquals(GloveVideo.Waiting, videoNow<String>(null, 0, 0, 3 * s))
        assertEquals(GloveVideo.Lost, videoNow<String>(null, 0, 0, 11 * s))
        assertEquals(GloveVideo.Live("a", 0), videoNow("a", 100 * s, 100 * s, 101 * s))
        assertEquals(GloveVideo.Live("a", 4), videoNow("a", 100 * s, 100 * s, 104 * s + s / 2))
        assertEquals(GloveVideo.Lost, videoNow("a", 100 * s, 100 * s, 111 * s))
    }

    @Test
    fun aSlowPhoneIsNotALostPicture() {
        // The glove goes on sending, but this phone hasn't finished one for a long time.
        assertEquals(GloveVideo.Waiting, videoNow<String>(null, 0, 19 * s, 20 * s))
        assertEquals(GloveVideo.Waiting, videoNow("a", 100 * s, 119 * s, 120 * s))
    }

    @Test
    fun aPictureThatStopsGetsOld() = runBlocking {
        val pictures = flow { emit(System.nanoTime()); delay(60_000) }
        val seen = withTimeout(5_000) { watchVideo(pictures, emptyFlow()) { it }.takeWhile { it !is GloveVideo.Live || it.ageS == 0 }.toList() }
        assertTrue("$seen", seen.any { it is GloveVideo.Live && it.ageS == 0 })
        assertTrue("$seen", seen.size <= 2)     // nothing is sent again while nothing changes
    }

    @Test
    fun aNewPictureIsShownAtOnce() = runBlocking {
        val pictures = MutableStateFlow<Long?>(null)
        val scope = CoroutineScope(Dispatchers.Default)
        val shown = MutableStateFlow<GloveVideo<Long>>(GloveVideo.Waiting)
        scope.launch { watchVideo(pictures.filterNotNull(), emptyFlow()) { it }.collect { shown.value = it } }
        for (i in 1..3) {
            val now = System.nanoTime()
            pictures.value = now
            withTimeout(400) { shown.first { (it as? GloveVideo.Live)?.picture == now } }
            delay(120)
        }
        scope.cancel()
    }
}
