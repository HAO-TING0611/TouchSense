package edu.saihs.touchsense.link

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

private const val OPEN_MS = 5_000L
private const val SILENCE_MS = 2_000L

/**
 * One WebSocket connection to the glove, from opening it until it closes, fails or is silent for 2 seconds.
 * Messages are handled one by one, with the time (System.nanoTime) they arrived. With [newestOnly],
 * messages that arrive while one is being handled replace each other. [onArrival] gets every message at once,
 * on the connection's own thread: it must not block.
 */
internal suspend fun OkHttpClient.session(
    request: Request,
    newestOnly: Boolean,
    onOpen: (WebSocket) -> Unit,
    onArrival: (ByteString, Long) -> Unit = { _, _ -> },
    onMessage: suspend (ByteString, Long) -> Unit,
) {
    val inbox = Channel<Pair<ByteString, Long>>(if (newestOnly) Channel.CONFLATED else Channel.UNLIMITED)
    val opened = Channel<Unit>(1)
    val ws = newWebSocket(request, object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { opened.trySend(Unit) }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val at = System.nanoTime()
            onArrival(bytes, at)
            inbox.trySend(bytes to at)
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { end() }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { end() }
        private fun end() { opened.close(); inbox.close() }
    })
    try {
        withTimeoutOrNull(OPEN_MS) { opened.receiveCatching().getOrNull() } ?: return
        onOpen(ws)
        while (true) {
            val (bytes, at) = withTimeoutOrNull(SILENCE_MS) { inbox.receiveCatching().getOrNull() } ?: return
            onMessage(bytes, at)
        }
    } finally {
        ws.cancel()
    }
}
