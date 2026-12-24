package edu.saihs.touchsense.ui.glove

import androidx.annotation.StringRes
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.link.GloveProtocol
import edu.saihs.touchsense.link.LastLink
import edu.saihs.touchsense.link.LinkProblem
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Direction
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.SharpState
import edu.saihs.touchsense.model.SharpStatus
import edu.saihs.touchsense.scene.Scene
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan

/** What the glove reports now, as Home and the page with its picture show it; the picture itself is a [GloveVideo]. */
data class GloveState(
    val connection: ConnectionState = ConnectionState.Disconnected,
    val status: DeviceStatus? = null,
    /** The functions switched on; null when unknown. */
    val functions: Set<GloveFunction>? = null,
    /** What the sharp-object recognition is doing; null when it is off. */
    val sharp: SharpStatus? = null,
    /** Why it has not been working for a while; null when it works, or is off. */
    val sharpProblem: SharpState? = null,
    /** The nearest object within the glove's reach; null when there is none, or when nobody knows: see [distanceLate]. */
    val nearestCm: Int? = null,
    val direction: Direction = Direction.AHEAD,
    /** Why there are no readings, if known. */
    val problem: LinkProblem? = null,
    /** The functions switched here whose new position the glove has not confirmed yet. */
    val pending: Set<GloveFunction> = emptySet(),
    /** How good the link is, 1-4 bars; null when unknown. */
    val signalBars: Int? = null,
    val weakSignal: Boolean = false,
    /** The link broke a moment ago and may be back any second: pages stay as they are, but without numbers. */
    val pausing: Boolean = false,
    /** What was known when the link broke. */
    val last: LastLink? = null,
    /** No distances have come for a second. That must never read as "nothing is near". */
    val distanceLate: Boolean = false,
    /** The motors that are switched on (Motor masks); without a link as the glove told last. */
    val motors: Int = Motor.SIX,
) {
    val connected get() = connection == ConnectionState.Connected

    /** Null when unknown. */
    fun on(function: GloveFunction): Boolean? = functions?.contains(function)
}

fun DeviceRepository.gloveState(): Flow<GloveState> {
    val signs = combine(connection.lately(), signal.map { it?.bars to (it?.weak == true) }.distinctUntilChanged(), lastLink, ::Triple)
    return combine(
        combine(connection, status, problem, ::Triple), combine(functions, pendingFunctions, motors, ::Triple), combine(sharp, sharp.lastingProblem(), ::Pair), distance, signs,
    ) { (connection, status, problem), (functions, pending, motors), (sharp, sharpProblem), distance, (lately, signal, last) ->
        GloveState(
            connection, status, functions, sharp, sharpProblem,
            distance?.nearestMm?.let { (it / 10f).roundToInt() }?.takeIf { it <= GloveProtocol.NEAR_MAX_CM }, distance?.direction ?: Direction.AHEAD, problem, pending,
            signal.first, signal.second, pausing = lately && connection != ConnectionState.Connected, last, distanceLate = distance == null, motors,
        )
    }.scan(GloveState()) { before, now -> if (now.pausing && now.functions == null) now.copy(functions = before.functions) else now }.drop(1)
}

/**
 * Whether there is a link, or was one until a moment ago. A weak one breaks and comes back within seconds: the pages
 * must not jump back and forth with it.
 */
internal fun Flow<ConnectionState>.lately(ms: Long = PAUSE_MS): Flow<Boolean> = channelFlow {
    var up = false
    collectLatest { c ->
        if (c == ConnectionState.Connected) up = true
        else if (up && c != ConnectionState.NoDevice) { delay(ms); up = false }
        else up = false
        send(up)
    }
}.distinctUntilChanged()

private const val PAUSE_MS = 10_000L

/**
 * What keeps the recognition from working, for a notice that doesn't flicker. With a weak video link it stops and goes
 * on all the time: the notice comes once it has been out of order for [CALM_MS] more than it worked, and goes when the
 * time it worked since has made up for that. Switching it off clears the notice at once, and so do new pictures when it
 * says that there are none.
 */
internal class LastingProblem(private val calmMs: Long = CALM_MS) {
    private var balanceMs = 0L
    private var state: SharpState? = null
    private var sinceMs = 0L
    private var shown: SharpState? = null

    fun next(now: SharpState?, nowMs: Long): SharpState? {
        val before = state
        if (before != null) balanceMs = (balanceMs + (nowMs - sinceMs) * if (before.isProblem) 1 else -1).coerceIn(0, calmMs)
        state = now
        sinceMs = nowMs
        if (now == null || before == SharpState.NO_VIDEO && !now.isProblem) balanceMs = 0
        shown = when {
            balanceMs == 0L -> null
            now!!.isProblem && (shown != null || balanceMs == calmMs) -> now
            shown == null && balanceMs == calmMs -> before      // it has just begun to work again
            else -> shown
        }
        return shown
    }

    /** When [next] will say something else if nothing changes until then; null if it won't. */
    val changesInMs: Long? get() = state?.let { s -> if (s.isProblem) (calmMs - balanceMs).takeIf { shown == null } else balanceMs.takeIf { shown != null } }

    private val SharpState.isProblem get() = this != SharpState.WATCHING && this != SharpState.STARTING
}

internal fun Flow<SharpStatus?>.lastingProblem(calmMs: Long = CALM_MS): Flow<SharpState?> = channelFlow {
    val lasting = LastingProblem(calmMs)
    fun now() = System.nanoTime() / 1_000_000
    map { it?.state }.distinctUntilChanged().collectLatest { state ->
        send(lasting.next(state, now()))
        lasting.changesInMs?.let { delay(it + 1); send(lasting.next(state, now())) }
    }
}.distinctUntilChanged()

private const val CALM_MS = 3_000L

/** The most important thing about what is in front of the hand, for the big text of the main card. */
data class Headline(
    /** What is said first and sets the color: what burns at a touch, a sharp object, other temperatures. Null: all is well. */
    val severity: Severity?,
    /** The name of the sharp object in view, if any. */
    @param:StringRes val sharp: Int?,
    /** What the temperature alone means; null when it is harmless or unknown. */
    val level: Severity?,
    /** The hottest spot in °C, or the coldest one when that is the danger; null without a thermal image. */
    val tempC: Float?,
)

fun levelOf(s: DeviceStatus): Severity? = when {
    s.hottestC >= s.criticalC -> Severity.CRITICAL
    s.hottestC >= s.warningC -> Severity.WARNING
    s.hottestC >= s.triggerC -> Severity.CAUTION
    s.coldestC <= s.coldC -> Severity.COLD
    else -> null
}

/** [scene]: what is marked on the picture that is on the screen. */
fun headline(g: GloveState, scene: Scene?): Headline {
    val s = g.status?.takeIf { it.sensorOk }
    val level = s?.let(::levelOf)
    // The glove's own limit counts for both; the picture may be a moment behind.
    val hazard = g.sharp?.seen ?: scene?.hazard?.takeIf { g.on(GloveFunction.SHARP) == true }
    val thing = scene?.let { sc -> sc.target?.takeIf { it.hazard == hazard }?.thing ?: sc.sharp.firstOrNull { it.hazard == hazard }?.thing }
    return Headline(
        severity = if (hazard != null && level != Severity.CRITICAL) Severity.SHARP else level,
        sharp = hazard?.let { thing?.labelRes ?: it.labelRes },
        level, s?.let { if (level == Severity.COLD) it.coldestC else it.hottestC },
    )
}
