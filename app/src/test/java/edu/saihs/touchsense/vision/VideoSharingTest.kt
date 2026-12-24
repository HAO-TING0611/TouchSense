package edu.saihs.touchsense.vision

import edu.saihs.touchsense.model.Thing
import edu.saihs.touchsense.vision.VisionState.Step
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** The camera's pictures are handed to a screen from the one video connection [SharpVision] holds. */
class VideoSharingTest {
    @Volatile private var running = true
    @Volatile private var camera: WebSocket? = null
    private val sent = CopyOnWriteArrayList<ByteArray>()
    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.Default)
    @Volatile private var lookMs = 0L
    private val cup = Recognized(Thing.CUP, null, false, 0.8f, Box(0.2f, 0.2f, 0.5f, 0.6f))
    private val eyes = object : SharpEyes {
        override fun look(jpeg: ByteArray): Look { Thread.sleep(lookMs); return Look.Clear(emptyList(), listOf(cup)) }
        override fun close() {}
    }
    private val vision = SharpVision({ eyes }, { sent.add(it) })

    @Before
    fun start() {
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { camera = webSocket }
        }
        repeat(2) { server.enqueue(MockResponse.Builder().webSocketUpgrade(listener).build()) }
        server.start()
        thread(isDaemon = true) {
            var n = 0
            while (running) {
                camera?.send(ByteArray(20).also { it[0] = n++.toByte(); it[6] = 7 }.toByteString())
                Thread.sleep(20)
            }
        }
    }

    @After
    fun stop() { running = false; scope.cancel(); server.close() }

    @Test
    fun recognitionSharesItsPictures() = runBlocking {
        val job = scope.launch { vision.run("127.0.0.1", server.port) { 0.5f } }
        withTimeout(10_000) {
            val pictures = vision.pictures.take(3).toList()
            assertTrue(pictures.zipWithNext().all { (a, b) -> b.frame.id > a.frame.id && b.arrivedNs >= a.arrivedNs })
            assertEquals(7, pictures[0].frame.jpeg[0].toInt())        // what follows the 6 bytes of id and time
            vision.state.first { it.step == Step.WATCHING }           // and the glove still gets its results
            assertTrue(sent.size >= 3)
        }
        job.cancel()
    }

    @Test
    fun slowRecognitionDoesNotHoldThePicturesBack() = runBlocking {
        lookMs = 500                                                  // the camera sends one every 20 ms
        val job = scope.launch { vision.run("127.0.0.1", server.port) { 0.5f } }
        withTimeout(10_000) {
            val pictures = vision.pictures.take(20).toList()
            val gaps = pictures.zipWithNext { a, b -> (b.arrivedNs - a.arrivedNs) / 1e6 }.sorted()
            assertTrue("typical gap ${gaps[gaps.size / 2]} ms", gaps[gaps.size / 2] < 100)
            vision.state.first { it.step == Step.WATCHING }           // recognition goes on at its own pace
        }
        job.cancel()
    }

    @Test
    fun aScreenGetsEachPictureWithWhatIsInIt() = runBlocking {
        val job = scope.launch { vision.run("127.0.0.1", server.port) { 0.5f } }
        withTimeout(10_000) {
            val views = vision.views.take(5).toList()
            assertTrue(views.all { it.seen == listOf(cup) && !it.dark })
            assertTrue(views.zipWithNext().all { (a, b) -> b.picture.frame.id > a.picture.frame.id })
            vision.state.first { it.step == Step.WATCHING }
        }
        job.cancel()
    }

    /** Only grasp assistance is on: names for the screen at a calm pace, and nothing for the glove. */
    @Test
    fun withoutTheSharpFunctionOnlyTheScreenGetsResults() = runBlocking {
        val job = scope.launch { vision.run("127.0.0.1", server.port, report = { false }, everyMs = { 200 }) { 0.5f } }
        withTimeout(10_000) {
            val views = vision.views.take(5).toList()
            val gaps = views.zipWithNext { a, b -> (b.picture.arrivedNs - a.picture.arrivedNs) / 1e6 }.sorted()
            assertTrue("typical gap ${gaps[gaps.size / 2]} ms", gaps[gaps.size / 2] in 150.0..400.0)
            assertEquals(listOf(cup), views.last().seen)
        }
        job.cancel()
        assertTrue(sent.isEmpty())
        assertEquals(Step.STARTING, vision.state.value.step)
    }

    @Test
    fun relayOnlyPassesThePicturesOn() = runBlocking {
        val job = scope.launch { vision.relay("127.0.0.1", server.port) }
        withTimeout(10_000) {
            assertNull(vision.views.first().seen)
            assertEquals(14, vision.pictures.first().frame.jpeg.size)
            vision.pictures.take(5).toList()
        }
        job.cancel()
        assertTrue(sent.isEmpty())
    }
}
