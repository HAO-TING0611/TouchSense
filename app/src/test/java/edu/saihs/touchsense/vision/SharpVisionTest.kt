package edu.saihs.touchsense.vision

import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.Detection
import edu.saihs.touchsense.model.Hazard
import edu.saihs.touchsense.vision.VisionState.Step
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** [SharpVision] with a real WebSocket server as the camera and a stand-in for the model. */
class SharpVisionTest {
    @Volatile private var look: Look = Look.Clear(emptyList())
    @Volatile private var lookMs = 0L
    @Volatile private var closed = false
    @Volatile private var gone = false
    private val sent = CopyOnWriteArrayList<ByteArray>()
    private val camera = FakeCamera()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val eyes = object : SharpEyes {
        override fun look(picture: SharpVision.Picture, keep: Boolean): Look { Thread.sleep(lookMs); return look }
        override fun close() { closed = true }
    }

    private fun box() = Box(0f, 0f, 1f, 1f)
    private fun id(result: ByteArray) = result[0].toInt() and 0xFF

    @After
    fun stop() { scope.cancel(); camera.close() }

    private fun test(vision: SharpVision, block: suspend () -> Unit) = runBlocking {
        val job = scope.launch { vision.run("127.0.0.1", camera.port) { 0.5f } }
        withTimeout(10_000) { block() }
        job.cancel()
        withTimeout(2_000) { job.join() }
    }

    private fun vision() = SharpVision({ eyes }, { sent.add(it) })

    @Test
    fun sendsAResultForEveryPictureEvenWhenNothingIsThere() = vision().let { v ->
        test(v) {
            v.state.first { it.step == Step.WATCHING }
            assertTrue(sent.size >= 3)
            assertEquals(0, sent.last()[8].toInt())
            look = Look.Clear(listOf(Detection(Hazard.SCISSORS, 0.8f, box())))
            assertEquals(Hazard.SCISSORS, v.state.first { it.seen != null }.seen)
            assertEquals(4, sent.last()[9].toInt())
        }
        assertTrue(closed)
    }

    @Test
    fun aSlowPhoneSeesItInEveryOtherPictureOnly() {
        var n = 0
        val scissors = Look.Clear(listOf(Detection(Hazard.SCISSORS, 0.8f, box())))
        val slow = object : SharpEyes {
            override fun look(picture: SharpVision.Picture, keep: Boolean): Look { Thread.sleep(60); return if (gone || n++ % 2 == 0) look else scissors }
            override fun close() {}
        }
        val v = SharpVision({ slow }, { sent.add(it) }, holdMs = 50)
        test(v) {
            v.state.first { it.seen != null }
            // Shown all the time while it is there, and gone soon after it is.
            assertNull(withTimeoutOrNull(800) { v.state.first { it.seen == null } })
            gone = true
            v.state.first { it.seen == null }
        }
    }

    @Test
    fun belowTheGlovesLimitItIsSentButNotShown() = vision().let { v ->
        test(v) {
            look = Look.Clear(listOf(Detection(Hazard.BLADE, 0.3f, box())))
            v.state.first { it.step == Step.WATCHING }
            assertEquals(null, v.state.value.seen)
            assertEquals(1, sent.last()[8].toInt())
        }
    }

    @Test
    fun saysNothingWhenItIsTooDark() = vision().let { v ->
        look = Look.TooDark
        test(v) {
            v.state.first { it.step == Step.TOO_DARK }
            assertTrue(sent.isEmpty())
        }
    }

    @Test
    fun aSlowPhoneSkipsToTheNewestPicture() = vision().let { v ->
        lookMs = 200
        test(v) {
            v.state.first { it.step == Step.WATCHING }
            assertTrue(id(sent[2]) - id(sent[1]) >= 5)
        }
    }

    @Test
    fun comesBackAfterTheVideoStops() = vision().let { v ->
        lookMs = 100
        test(v) {
            v.state.first { it.step == Step.WATCHING }
            val old = camera.socket!!
            camera.socket = null
            old.close(1001, null)
            v.state.first { it.step == Step.NO_VIDEO }
            v.state.first { it.step == Step.STARTING }      // pictures come again, the results do not count yet
            v.state.first { it.step == Step.WATCHING }
        }
    }

    /** Switched off and on again, the object from before may be long gone. */
    @Test
    fun forgetsWhatItSawWhenItEnds() = vision().let { v ->
        look = Look.Clear(listOf(Detection(Hazard.SCISSORS, 0.8f, box())))
        test(v) { v.state.first { it.seen != null } }
        assertEquals(VisionState(), v.state.value)
    }

    /** The model holds a lot of memory outside of Java, which only close() gives back. */
    @Test
    fun closesTheModelWhenCancelledWhileItLoads() = runBlocking {
        val loading = CompletableDeferred<Unit>()
        val v = SharpVision({ loading.complete(Unit); Thread.sleep(200); eyes }, { true })
        val job = scope.launch { v.run("127.0.0.1", camera.port) { 0.5f } }
        withTimeout(2_000) { loading.await() }
        job.cancelAndJoin()
        assertTrue(closed)
    }

    @Test
    fun saysWhenThePhoneCannotRunTheModel() = SharpVision({ throw UnsatisfiedLinkError() }, { true }).let { v ->
        test(v) { v.state.first { it.step == Step.BROKEN } }
        Unit
    }
}
