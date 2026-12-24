package edu.saihs.touchsense.link

import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.Feature
import edu.saihs.touchsense.model.Motor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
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
    @Volatile private var oldAnswer = false       // while they get lost, the answer to an earlier change arrives
    @Volatile private var stage = 0
    @Volatile private var streams = 0
    @Volatile private var ignoreStreams = false
    @Volatile private var hotAt: Int? = null      // the pixel in the middle of a hot spot
    @Volatile private var near = true             // the distance sensor sees something
    @Volatile private var errors = 0
    @Volatile private var ignoreAll = 0           // how many "send all settings" requests lose the motor setting
    private val params = java.util.concurrent.ConcurrentHashMap(mapOf(1 to 5000, 2 to 6000, 3 to 500, 5 to 150, 8 to Motor.ALL, 9 to 255, 10 to 1))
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
                    if (ignoreParamSet > 0) { ignoreParamSet--; if (oldAnswer) sendParam(webSocket, p.id, 0); return }
                    // Like the firmware: caution must stay below warning, and one motor must stay on.
                    val refused = p.id == 1 && p.value >= params[2]!! || p.id == 2 && p.value <= params[1]!! || p.id == 8 && p.value == 0
                    if (!refused) params[p.id] = p.value
                    sendParam(webSocket, p.id, if (refused) 4 else 0)
                }
                GloveProtocol.TEST_RUN -> {
                    testRuns += m.payload
                    strengthOfTest = params[9]!!
                    webSocket.send(message(GloveProtocol.TEST_RESULT, byteArrayOf(m.payload[0], testVerdict, 0, 0)))
                }
            }
        }
    }

    @Volatile private var testVerdict: Byte = 0
    private val testRuns = CopyOnWriteArrayList<ByteArray>()
    @Volatile private var strengthOfTest = 0      // the strength that was set when a test arrived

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
                    if (sensorAlive) ws.send(message(GloveProtocol.STATUS, ByteArray(28).also { it[0] = version.toByte(); it[1] = 3; it[2] = features.toByte(); it[5] = 87; it[4] = stage.toByte(); it[11] = streams.toByte(); it[12] = errors.toByte() }))
                    if (streams and 2 != 0) ws.send(message(GloveProtocol.THERMAL_FRAME, ByteArray(1536) { if (it % 2 == 0) 0 else if (hotAt?.let { hot -> it / 2 - hot in -1..1 } == true) 0x1A else 0x0A }))
                    if (streams and 1 != 0) ws.send(message(GloveProtocol.TOF_FRAME, ByteArray(128) { if (near && it % 2 == 1) 1 else 0 }))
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

    /** Something hot, with the nearest object at 100 mm. [level]: 2 = hot, 3 = very hot. */
    private fun heatWarning(level: Byte = 2, on: Boolean = true) =
        message(GloveProtocol.EVENT, ByteArray(16).also { it[4] = if (on) 1 else 2; it[5] = level; it[9] = 0x1A; it[10] = 100 })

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
        assertEquals(Motor.ALL, settings()[8])
    }

    @Test
    fun asksForDistancesOnlyWhileSomethingShowsThem() = test {
        link.thermal.first { it != null }
        assertEquals(GloveStatus.STREAM_THERMAL, streams)
        val page = launch { link.distance.collect {} }
        while (streams != GloveStatus.STREAM_THERMAL or GloveStatus.STREAM_TOF) delay(10)
        page.cancel()
        while (streams != GloveStatus.STREAM_THERMAL) delay(10)
        while (link.distance.value != null) delay(10)            // and the last one does not stay
    }

    /** The critical level may be reached long after the warning. Its entry in the history needs a side, and that needs a distance. */
    @Test
    fun asksForDistancesWhileSomethingIsVeryHot() = test {
        hotAt = 5 * Heat.WIDTH + 22
        link.thermal.first { it?.hotSide == Direction.RIGHT }
        phone!!.send(heatWarning(level = 3))
        while (streams != GloveStatus.STREAM_THERMAL or GloveStatus.STREAM_TOF) delay(10)
        delay(1_200)                                             // longer than the distance of the warning counts
        assertEquals(256, link.distance.value!!.nearestMm)
        phone!!.send(heatWarning(level = 3, on = false))
        while (streams != GloveStatus.STREAM_THERMAL) delay(10)
    }

    /** Without a page that shows distances the glove sends none. But its warning says how far away the nearest object is. */
    @Test
    fun knowsTheSideOfAHotThingInTheBackground() = test {
        hotAt = 5 * Heat.WIDTH + 22
        link.thermal.first { it?.hotSide == Direction.RIGHT }
        phone!!.send(heatWarning())
        link.thermal.first { it?.hotSide == Direction.AHEAD }
        assertNull(link.distance.value)
        link.thermal.first { it?.hotSide == Direction.RIGHT }      // that distance soon says nothing any more
        errors = GloveStatus.ERR_TOF
        link.state.first { it.glove!!.has(GloveStatus.ERR_TOF) }
        phone!!.send(heatWarning())
        delay(300)
        assertEquals("the sensor is broken", Direction.RIGHT, link.thermal.value!!.hotSide)
    }

    /** As in the glove: then the hot thing counts as 300 mm away, not as far as the warning said. */
    @Test
    fun distancesThatShowNothingNearReplaceTheOneOfTheWarning() = test {
        hotAt = 5 * Heat.WIDTH + 22
        near = false
        val page = launch { link.distance.collect {} }
        assertNull(link.distance.first { it != null }!!.nearestMm)
        link.reports.onSubscription { phone!!.send(heatWarning()) }.first { it is GloveLink.Report.Alert }
        assertEquals(Direction.RIGHT, link.thermal.drop(1).first()!!.hotSide)
        page.cancel()
    }

    @Test
    fun aSensorBoardThatIsBackGetsTimeForItsFirstImage() = test {
        link.thermal.first { it != null }
        sensorAlive = false
        streams = 0
        link.state.first { it.glove == null }
        delay(2_200)                                             // longer than an image may take
        sensorAlive = true
        assertFalse(ready().thermalLate)
    }

    @Test
    fun knowsThatTheGloveWasSavingPowerWhenTheLinkBroke() = test {
        ready()
        stage = 1
        link.state.first { it.cameraOff }
        connections[0].close(1001, null)
        assertTrue(link.last.first { it != null }!!.lowBattery)
    }

    @Test
    fun forgetsImagesWhenTheyStop() = test {
        link.thermal.first { it != null }
        link.distance.first { it != null }
        ignoreStreams = true
        streams = 0
        assertNull(link.thermal.first { it == null })
        assertNull(link.distance.first { it == null })
        streams = GloveStatus.STREAM_THERMAL or GloveStatus.STREAM_TOF
        assertEquals("the first one after the pause already knows the object", 256, link.distance.first { it != null }!!.nearestMm)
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
    fun theAnswerToAnEarlierChangeDoesNotCount() = test {
        settings()
        ignoreParamSet = 1
        oldAnswer = true
        assertTrue(link.setParam(1) { 5100 })
        assertEquals(5100, link.state.value.params[1])
        assertEquals(2, paramSets.size)
    }

    /** Its firmware still counts ERM1 and ERM3 as well. */
    @Test
    fun aGloveWithOlderFirmwareHasFourMotors() = test {
        params[8] = 0x3F
        assertEquals(Motor.ALL, settings()[8])
        assertTrue(link.setParam(8) { it and Motor.LEFT.mask.inv() })
        assertEquals(listOf(8 to 0x32), paramSets.toList())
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

    /** The glove tests its motors with the strength that is set. So a new one has to be there before the test. */
    @Test
    fun aNewStrengthArrivesBeforeTheTest() = test {
        settings()
        val change = async(start = CoroutineStart.UNDISPATCHED) { link.setParam(GloveProtocol.P_MOTOR_MAX) { 64 } }    // as after a touch
        assertTrue(link.testMotors())
        assertEquals(64, strengthOfTest)
        assertTrue(change.await())
    }
}
