package edu.saihs.touchsense.link

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** [GloveLink] against a real WebSocket server that behaves like the glove. */
class GloveLinkTest {
    @Volatile private var version = 1
    @Volatile private var features = 7
    @Volatile private var ignoreModeSet = 0       // how many MODE_SET messages get lost
    @Volatile private var sensorAlive = true
    @Volatile private var silent = false
    @Volatile private var running = true
    @Volatile private var phone: WebSocket? = null
    @Volatile private var ignoreParamSet = 0
    @Volatile private var streams = 0
    @Volatile private var ignoreStreams = false
    @Volatile private var ignoreAll = 0           // how many "send all settings" requests lose the motor setting
    private val params = java.util.concurrent.ConcurrentHashMap(mapOf(1 to 5000, 2 to 6000, 3 to 500, 5 to 150, 8 to 0x3F, 9 to 255, 10 to 1))
    private val paramSets = CopyOnWriteArrayList<Pair<Int, Int>>()
    private val modeSets = CopyOnWriteArrayList<Int>()
    private val connections = CopyOnWriteArrayList<WebSocket>()

    private val server = MockWebServer()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val link = GloveLink()

    private val glove = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) { phone = webSocket; connections += webSocket }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val m = GloveProtocol.decode(bytes.toByteArray()) ?: return
            when (m.type) {
                GloveProtocol.MODE_SET -> {
                    modeSets += m.payload[0].toInt()
                    if (ignoreModeSet > 0) ignoreModeSet-- else features = m.payload[0].toInt()
                }
                GloveProtocol.STREAM_CTRL -> if (!ignoreStreams) streams = m.payload[0].toInt()
                GloveProtocol.PARAM_GET -> {
                    val id = m.payload[0].toInt() and 0xFF
                    val skip = if (id == GloveProtocol.P_ALL && ignoreAll > 0) { ignoreAll--; 8 } else -1
                    params.keys.filter { (id == GloveProtocol.P_ALL || it == id) && it != skip }.forEach { sendParam(webSocket, it, 0) }
                }
                GloveProtocol.PARAM_SET -> {
                    val p = GloveProtocol.parseParam(m.payload)!!
                    paramSets += p.id to p.value
                    if (ignoreParamSet > 0) { ignoreParamSet--; return }
                    // Like the firmware: caution must stay below warning, and one motor must stay on.
                    val refused = p.id == 1 && p.value >= params[2]!! || p.id == 2 && p.value <= params[1]!! || p.id == 8 && p.value == 0
                    if (!refused) params[p.id] = p.value
                    sendParam(webSocket, p.id, if (refused) 4 else 0)
                }
                GloveProtocol.TEST_RUN -> {
                    testRuns += m.payload
                    webSocket.send(message(GloveProtocol.TEST_RESULT, byteArrayOf(m.payload[0], testVerdict, 0, 0)))
                }
            }
        }
    }

    @Volatile private var testVerdict: Byte = 0
    private val testRuns = CopyOnWriteArrayList<ByteArray>()

    private fun sendParam(ws: WebSocket, id: Int, result: Int) {
        ws.send(message(GloveProtocol.PARAM_VALUE, GloveProtocol.paramSet(id, params[id]!!).also { it[1] = result.toByte() }))
    }

    @Before
    fun start() {
        repeat(5) { server.enqueue(MockResponse.Builder().webSocketUpgrade(glove).build()) }
        server.start()
        thread(isDaemon = true) {
            while (running) {
                if (!silent) phone?.let { ws ->
                    ws.send(message(GloveProtocol.HEARTBEAT, ByteArray(18).also { it[0] = version.toByte(); it[1] = if (sensorAlive) 0x0D else 0x05 }))
                    if (sensorAlive) ws.send(message(GloveProtocol.STATUS, ByteArray(28).also { it[0] = version.toByte(); it[1] = 3; it[2] = features.toByte(); it[5] = 87; it[11] = streams.toByte() }))
                    if (streams and 2 != 0) ws.send(message(GloveProtocol.THERMAL_FRAME, ByteArray(1536) { if (it % 2 == 0) 0 else 0x0A }))
                    if (streams and 1 != 0) ws.send(message(GloveProtocol.TOF_FRAME, ByteArray(128) { if (it % 2 == 0) 0 else 1 }))
                }
                Thread.sleep(50)
            }
        }
        scope.launch { link.run("127.0.0.1", server.port) }
    }

    @After
    fun stop() {
        running = false
        scope.cancel()
        server.close()
    }

    private fun message(type: Int, payload: ByteArray) = GloveProtocol.encode(type, 0, payload).toByteString()

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(15_000, block) }

    private suspend fun ready() = link.state.first { it.glove != null }

    @Test
    fun showsStatusAndBattery() = test {
        assertEquals(87, ready().glove!!.batteryPercent)
        assertTrue(link.state.first { it.camera != null }.camera!!.cameraOk)
    }

    @Test
    fun switchesOneFeatureAndKeepsTheOthers() = test {
        ready()
        assertTrue(link.setFeatures(off = Feature.THERMAL))
        assertEquals(Feature.SHARP or Feature.GRASP, link.state.value.glove!!.features)
        assertTrue(link.setFeatures(on = Feature.THERMAL))
        assertEquals(7, link.state.first { it.glove?.features == 7 }.glove!!.features)
        assertNull(link.wantedFeatures.value)
    }

    @Test
    fun sendsAgainWhenAMessageIsLost() = test {
        ready()
        ignoreModeSet = 2
        assertTrue(link.setFeatures(off = Feature.SHARP))
        assertEquals(listOf(6, 6, 6), modeSets.toList())
    }

    @Test
    fun givesUpAfterThreeTries() = test {
        ready()
        ignoreModeSet = 100
        assertFalse(link.setFeatures(off = Feature.SHARP))
        assertEquals(3, modeSets.size)
        assertNull(link.wantedFeatures.value)          // the switch goes back to what the glove says
        assertEquals(7, link.state.value.glove!!.features)
    }

    @Test
    fun twoQuickTapsBothCount() = test {
        ready()
        ignoreModeSet = 1
        val first = async { link.setFeatures(off = Feature.SHARP) }
        link.wantedFeatures.first { it == 6 }
        val second = async { link.setFeatures(off = Feature.GRASP) }
        assertTrue(first.await())
        assertTrue(second.await())
        assertEquals(Feature.THERMAL, link.state.value.glove!!.features)
    }

    @Test
    fun reconnectsAfterTheGloveGoesAway() = test {
        ready()
        connections[0].close(1001, null)
        link.state.first { !it.open }
        ready()
        assertEquals(2, connections.size)
    }

    @Test
    fun reconnectsWhenTheGloveGoesSilent() = test {
        ready()
        silent = true
        link.state.first { !it.open }
        silent = false
        ready()
        assertEquals(2, connections.size)
    }

    @Test
    fun hidesOldStatusWhenTheSensorBoardStops() = test {
        ready()
        sensorAlive = false
        val s = link.state.first { it.glove == null }
        assertTrue(s.open)
        assertFalse(s.camera!!.sensorBoardAlive)
        assertFalse(link.setFeatures(off = Feature.SHARP))
        assertTrue(modeSets.isEmpty())
    }

    @Test
    fun sendsNothingToAnotherProtocolVersion() = test {
        version = 2
        link.state.first { it.incompatible }
        assertNull(link.state.value.glove)
        assertFalse(link.setFeatures(off = Feature.SHARP))
        assertTrue(modeSets.isEmpty())
    }

    private suspend fun settings() = link.state.first { it.params.keys.containsAll(GloveLink.NEEDED_PARAMS) }.params

    @Test
    fun asksForImagesAndSettingsAfterConnecting() = test {
        assertEquals(params.toMap(), settings())
        assertEquals(2560, link.thermal.first { it != null }!!.peak)
        assertEquals(256, link.distance.first { it?.nearestMm != null }!!.nearestMm)
    }

    @Test
    fun asksAgainForASettingThatGotLost() = test {
        ignoreAll = 1
        assertEquals(0x3F, settings()[8])
    }

    @Test
    fun forgetsImagesWhenTheyStop() = test {
        link.thermal.first { it != null }
        ignoreStreams = true
        streams = 0
        assertNull(link.thermal.first { it == null })
        assertNull(link.distance.first { it == null })
    }

    @Test
    fun changesASettingAndResendsWhenLost() = test {
        settings()
        ignoreParamSet = 2
        assertTrue(link.setParam(1) { it + 100 })
        assertEquals(5100, link.state.value.params[1])
        assertEquals(List(3) { 1 to 5100 }, paramSets.toList())
    }

    @Test
    fun reportsARefusedSetting() = test {
        settings()
        assertFalse(link.setParam(1) { 7000 })
        assertEquals(5000, link.state.value.params[1])
        assertEquals(1, paramSets.size)
    }

    @Test
    fun motorTestTellsWhetherItStarted() = test {
        ready()
        assertTrue(link.testMotors())
        testVerdict = 5
        assertFalse(link.testMotors())
    }

    @Test
    fun namesTheMotorAndTimeOfASingleTest() = test {
        ready()
        withTimeout(5_000) { link.testReplies.onSubscription { assertTrue(link.startTest(GloveProtocol.TEST_MOTOR, 4, 1_000)) }.first() }
        assertArrayEquals(byteArrayOf(0x10, 4, 0, 0, 0xE8.toByte(), 3), testRuns.single())
    }
}
