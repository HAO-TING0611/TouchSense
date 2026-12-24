package edu.saihs.touchsense.vision

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import kotlin.concurrent.thread

/** A real WebSocket server that sends a picture every 20 ms, as the glove's camera does: byte 0 counts them, byte 6 is always 7. */
internal class FakeCamera {
    /** The connection that gets the pictures; null while there is none. */
    @Volatile var socket: WebSocket? = null
    @Volatile private var running = true
    private val server = MockWebServer()
    val port get() = server.port

    init {
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { socket = webSocket }
        }
        repeat(3) { server.enqueue(MockResponse.Builder().webSocketUpgrade(listener).build()) }
        server.start()
        thread(isDaemon = true) {
            var n = 0
            while (running) {
                socket?.send(ByteArray(20).also { it[0] = n++.toByte(); it[6] = 7 }.toByteString())
                Thread.sleep(20)
            }
        }
    }

    fun close() {
        running = false
        server.close()
    }
}
