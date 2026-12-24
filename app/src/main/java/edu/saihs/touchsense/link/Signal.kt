package edu.saihs.touchsense.link

import kotlin.math.exp
import kotlin.math.roundToInt

/** How well the glove hears the phone, smoothed over some seconds. */
data class Signal(
    val dbm: Int,
    /** So weak that the picture stops now and then and the link may break. It takes a clearly better one to end that. */
    val weak: Boolean,
) {
    /** 1-4, for a sign with four bars; only a weak signal has one. */
    val bars: Int get() = if (weak) 1 else 2 + LIMITS.count { dbm >= it }

    companion object {
        /** With this glove -78 dBm already meant pauses of seconds, and -39 none at all. */
        const val WEAK_DBM = -75
        const val FINE_DBM = -71
        /** As Android draws its own Wi-Fi sign. */
        private val LIMITS = listOf(-66, -55)
    }
}

/** What was known when the link broke. [lowBattery]: the glove was saving power, and then it switches its Wi-Fi off itself. */
data class LastLink(val signal: Signal?, val lowBattery: Boolean)

/** The strength of the link in the last minutes, and when there was none. Times are milliseconds of any steady clock. */
class SignalLog {
    private class Second(val at: Long, val dbm: Int)

    private val heard = ArrayDeque<Second>()
    private val drops = ArrayDeque<Long>()
    private var smooth = 0.0
    private var heardAt = 0L
    private var weak = false
    private var linked = false

    /** The glove told how well it hears the phone; null when it doesn't know. */
    @Synchronized
    fun heard(dbm: Int?, now: Long): Signal? {
        if (dbm == null) return null
        // The last value from before a pause says nothing about now.
        smooth = if (!linked || now - heardAt > 5_000) dbm.toDouble() else smooth + (dbm - smooth) * (1 - exp(-(now - heardAt) / SMOOTH_MS))
        weak = if (!linked) smooth < Signal.WEAK_DBM else if (weak) smooth < Signal.FINE_DBM else smooth < Signal.WEAK_DBM
        heardAt = now
        linked = true
        val value = smooth.roundToInt()
        if (heard.isEmpty() || now - heard.last().at >= 1_000) heard += Second(now, value)
        forget(now)
        return Signal(value, weak)
    }

    /** The link broke, or the user ended it. */
    @Synchronized
    fun lost(now: Long) {
        linked = false
        drops += now
        forget(now)
    }

    /** How often the link broke in the last [KEEP_MS]. */
    @Synchronized
    fun drops(now: Long): Int { forget(now); return drops.size }

    /** One value for each of the last [seconds], the oldest first; null where nothing was heard from the glove. */
    @Synchronized
    fun trace(seconds: Int, now: Long): List<Int?> {
        val out = arrayOfNulls<Int>(seconds)
        // A value counts for its own second and the next one: they don't come at an exact pace.
        for (h in heard) for (late in 1 downTo 0) {
            val i = seconds - 1 - ((now - h.at) / 1_000).toInt() + late
            if (i in 0 until seconds && (late == 0 || out[i] == null)) out[i] = h.dbm
        }
        return out.toList()
    }

    @Synchronized
    fun clear() { heard.clear(); drops.clear(); linked = false }

    private fun forget(now: Long) {
        while (heard.isNotEmpty() && now - heard.first().at > KEEP_MS) heard.removeFirst()
        while (drops.isNotEmpty() && now - drops.first() > KEEP_MS) drops.removeFirst()
    }

    companion object {
        const val KEEP_MS = 10 * 60_000L
        private const val SMOOTH_MS = 2_000.0
    }
}
