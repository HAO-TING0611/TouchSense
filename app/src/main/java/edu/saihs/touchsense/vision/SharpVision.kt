package edu.saihs.touchsense.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.stayConnected
import edu.saihs.touchsense.model.Detection
import edu.saihs.touchsense.model.Hazard
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.ByteString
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
    /** Without [keep] nobody else needs the picture's bitmap, and it can be freed at once. */
    fun look(picture: SharpVision.Picture, keep: Boolean): Look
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
    private val _state = MutableStateFlow(VisionState())
    val state: StateFlow<VisionState> = _state.asStateFlow()

    /** One picture of the glove's camera and when it arrived (System.nanoTime). */
    class Picture(val frame: GloveProtocol.VideoFrame, val arrivedNs: Long) {
        /** Decoded once for the recognition and the screens; null when it is not a whole JPEG. */
        val bitmap: Bitmap? by lazy { BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size) }
    }

    private val _pictures = MutableSharedFlow<Picture>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Every picture as it arrives, for a screen that shows the video: the glove serves one video connection only. */
    val pictures: SharedFlow<Picture> = _pictures

    /**
     * One picture and everything recognised in it, which took [ms]; [seen] is null when nothing was looked for, or it
     * was too dark.
     */
    class View(val picture: Picture, val seen: List<Recognized>?, val ms: Int? = null)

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
            open()   // called directly: withContext would lose the model, and never close it, when cancelled meanwhile
        } catch (e: Throwable) {   // also when the phone's processor has no matching library
            _state.value = VisionState(VisionState.Step.BROKEN)
            return
        }
        eyes.use {
            // What was seen last must not show up when it starts again.
            try { watch(host, port, sockets, eyes, report, everyMs, limit) } finally { _state.value = VisionState() }
        }
    }

    /** Only passes the pictures on in [pictures] and [views], for a screen that shows the video while recognition is switched off. */
    suspend fun relay(host: String, port: Int = VIDEO_PORT, sockets: SocketFactory? = null) {
        stayConnected(host, port, sockets, newestOnly = true, onArrival = { bytes, arrived ->
            picture(bytes, arrived)?.let { _pictures.tryEmit(it); _views.tryEmit(View(it, null)) }
        }) { _, _ -> }
    }

    /** Hands a picture to the screen as it arrives, without waiting for the recognition of the one before. */
    private fun share(bytes: ByteString, arrived: Long) {
        if (_pictures.subscriptionCount.value > 0) picture(bytes, arrived)?.let(_pictures::tryEmit)
    }

    private fun picture(bytes: ByteString, arrived: Long): Picture? = GloveProtocol.parseVideo(bytes.toByteArray())?.let { Picture(it, arrived) }

    private suspend fun watch(
        host: String, port: Int, sockets: SocketFactory?, eyes: SharpEyes, report: () -> Boolean, everyMs: () -> Long, limit: () -> Float,
    ) {
        var sent = 0
        var seen: Hazard? = null
        var seenAt = 0L
        var without = 0
        stayConnected(
            host, port, sockets, newestOnly = true,
            onOpen = { sent = 0; seen = null },
            onClosed = { _state.value = VisionState(VisionState.Step.NO_VIDEO) },
            onArrival = ::share,
        ) { bytes, arrived ->
            val picture = picture(bytes, arrived) ?: return@stayConnected
            // Asked once only: a screen that opens during the recognition must not get a bitmap that is freed.
            val shown = _views.subscriptionCount.value > 0
            // A screen may want the pictures without names, and then nobody needs the model.
            if (!shown && !report()) { sent = 0; _state.value = VisionState(); return@stayConnected }
            val start = System.nanoTime()
            val look = eyes.look(picture, keep = shown)
            if (look != Look.Unreadable) {
                val took = ((System.nanoTime() - start) / 1_000_000).toInt()
                if (shown) _views.tryEmit(View(picture, (look as? Look.Clear)?.all, took))
                if (!report()) {
                    sent = 0
                    _state.value = VisionState()
                    delay(everyMs() - (System.nanoTime() - arrived) / 1_000_000)
                    return@stayConnected
                }
            }
            when (look) {
                Look.Unreadable -> return@stayConnected
                Look.TooDark -> { sent = 0; _state.value = VisionState(VisionState.Step.TOO_DARK) }
                is Look.Clear -> {
                    val ms = ((System.nanoTime() - arrived) / 1_000_000).toInt()
                    if (!send(GloveProtocol.visionResult(picture.frame, ms, look.sharp))) { sent = 0; return@stayConnected }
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
        const val FIRST_RESULTS = 3
    }
}
