package edu.saihs.touchsense.vision

import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.session
import edu.saihs.touchsense.model.Hazard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** What one picture shows. */
sealed interface Look {
    /** Not a whole JPEG. */
    data object Unreadable : Look
    data object TooDark : Look
    /** [sharp]: surest first; empty when there is nothing sharp. [all]: everything recognised, harmless things too. */
    class Clear(val sharp: List<Detection>, val all: List<Recognized> = emptyList()) : Look
}

interface SharpEyes : AutoCloseable {
    fun look(jpeg: ByteArray): Look
}

data class VisionState(val step: Step = Step.STARTING, val seen: Hazard? = null) {
    enum class Step { STARTING, WATCHING, TOO_DARK, NO_VIDEO, BROKEN }
}

/**
 * Gets the glove's video (WebSocket 82), looks for sharp objects and gives the glove one result per picture.
 * The glove decides whether to warn. A result without objects says "nothing sharp here", so none is sent
 * when the picture is too dark to tell; the glove then lets the wearer feel that recognition does not work.
 */
class SharpVision(
    private val open: () -> SharpEyes, private val send: (ByteArray) -> Boolean,
    /** Keeps what was seen on the screen for this long, so that it does not flicker. */
    private val holdMs: Long = 1_000,
) {
    private val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).build()

    private val _state = MutableStateFlow(VisionState())
    val state: StateFlow<VisionState> = _state.asStateFlow()

    /** One picture of the glove's camera and when it arrived (System.nanoTime). */
    class Picture(val frame: GloveProtocol.VideoFrame, val arrivedNs: Long)

    private val _pictures = MutableSharedFlow<Picture>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Every picture as it arrives, for a screen that shows the video: the glove serves one video connection only. */
    val pictures: SharedFlow<Picture> = _pictures

    /**
     * One picture and everything recognised in it, which took [ms]; [seen] is null when nothing was looked for, or it
     * was too [dark].
     */
    class View(val picture: Picture, val seen: List<Recognized>?, val dark: Boolean = false, val ms: Int? = null)

    private val _views = MutableSharedFlow<View>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Every picture that was looked at, with its own result, for a screen that marks what is in it. [relay]: every picture. */
    val views: SharedFlow<View> = _views

    /**
     * Keeps watching until the calling coroutine is cancelled; returns only when this phone can't run the model.
     * [limit] is the glove's own limit for warnings (0-1). While [report] says no, the glove gets no results: then
     * nothing is urgent, and one picture every [everyMs] is enough for the screen.
     */
    suspend fun run(
        host: String, port: Int = VIDEO_PORT, sockets: SocketFactory? = null,
        report: () -> Boolean = { true }, everyMs: () -> Long = { 0 }, limit: () -> Float,
    ) {
        _state.value = VisionState()
        val eyes = try {
            withContext(Dispatchers.IO) { open() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {   // also when the phone's processor has no matching library
            _state.value = VisionState(VisionState.Step.BROKEN)
            return
        }
        eyes.use {
            val client = if (sockets == null) http else http.newBuilder().socketFactory(sockets).build()
            val request = Request.Builder().url("ws://$host:$port/").build()
            while (true) {
                watch(client, request, eyes, report, everyMs, limit)
                _state.value = VisionState(VisionState.Step.NO_VIDEO)
                delay(RETRY_MS)
            }
        }
    }

    /** Only passes the pictures on in [pictures] and [views], for a screen that shows the video while recognition is switched off. */
    suspend fun relay(host: String, port: Int = VIDEO_PORT, sockets: SocketFactory? = null) {
        val client = if (sockets == null) http else http.newBuilder().socketFactory(sockets).build()
        val request = Request.Builder().url("ws://$host:$port/").build()
        while (true) {
            client.session(request, newestOnly = true, onOpen = {}, onArrival = { bytes, at -> share(bytes, at); show(bytes, at) }) { _, _ -> }
            delay(RETRY_MS)
        }
    }

    /** Hands a picture to the screen as it arrives, without waiting for the recognition of the one before. */
    private fun share(bytes: ByteString, arrived: Long) {
        if (_pictures.subscriptionCount.value == 0) return
        GloveProtocol.parseVideo(bytes.toByteArray())?.let { _pictures.tryEmit(Picture(it, arrived)) }
    }

    private fun show(bytes: ByteString, arrived: Long) {
        if (_views.subscriptionCount.value == 0) return
        GloveProtocol.parseVideo(bytes.toByteArray())?.let { _views.tryEmit(View(Picture(it, arrived), null)) }
    }

    private suspend fun watch(client: OkHttpClient, request: Request, eyes: SharpEyes, report: () -> Boolean, everyMs: () -> Long, limit: () -> Float) {
        var sent = 0
        var seen: Hazard? = null
        var seenAt = 0L
        var without = 0
        client.session(request, newestOnly = true, onOpen = {}, onArrival = ::share) { bytes, arrived ->
            val frame = GloveProtocol.parseVideo(bytes.toByteArray()) ?: return@session
            val start = System.nanoTime()
            val look = eyes.look(frame.jpeg)
            if (look != Look.Unreadable) {
                val took = ((System.nanoTime() - start) / 1_000_000).toInt()
                _views.tryEmit(View(Picture(frame, arrived), (look as? Look.Clear)?.all, look == Look.TooDark, took))
                if (!report()) {
                    sent = 0
                    _state.value = VisionState()
                    delay(everyMs() - (System.nanoTime() - arrived) / 1_000_000)
                    return@session
                }
            }
            when (look) {
                Look.Unreadable -> return@session
                Look.TooDark -> { sent = 0; _state.value = VisionState(VisionState.Step.TOO_DARK) }
                is Look.Clear -> {
                    val ms = ((System.nanoTime() - arrived) / 1_000_000).toInt()
                    if (!send(GloveProtocol.visionResult(frame, ms, look.sharp))) { sent = 0; return@session }
                    val sure = look.sharp.firstOrNull { it.confidence >= limit() }
                    if (sure != null) { seen = sure.hazard; seenAt = System.nanoTime(); without = 0 }
                    // A slow phone looks in two of the four directions at a time: one picture without it does not say it is gone.
                    else if (++without >= 2 && System.nanoTime() - seenAt > holdMs * 1_000_000) seen = null
                    // The glove needs a moment before it takes the results as working.
                    if (++sent >= FIRST_RESULTS) _state.value = VisionState(VisionState.Step.WATCHING, seen)
                    else if (_state.value.step == VisionState.Step.NO_VIDEO) _state.value = VisionState()
                }
            }
        }
    }

    private companion object {
        const val VIDEO_PORT = 82
        const val RETRY_MS = 1_000L
        const val FIRST_RESULTS = 3
    }
}
