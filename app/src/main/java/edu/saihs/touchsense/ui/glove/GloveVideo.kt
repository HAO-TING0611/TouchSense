package edu.saihs.touchsense.ui.glove

import edu.saihs.touchsense.link.DeviceRepository
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What the place for the glove's picture shows. */
sealed interface GloveVideo<out P> {
    /** The user doesn't want the picture on Home. */
    data object Hidden : GloveVideo<Nothing>
    /** The first picture is on its way, or this phone is still working on it. */
    data object Waiting : GloveVideo<Nothing>
    /** The glove sends none. */
    data object Lost : GloveVideo<Nothing>
    /** [ageS]: 0 while pictures keep coming, else how many seconds old this one is. */
    data class Live<P>(val picture: P, val ageS: Int) : GloveVideo<P>
}

/** From this age on a picture says how old it is, so that nobody takes it for what is there now. */
const val STALE_NS = 2_000_000_000L
/** From this age on it is no use any more. The glove needs a few seconds for the first one. */
const val LOST_NS = 10_000_000_000L

/**
 * [picture]: the newest one that is ready to be shown, which arrived at [arrivedNs]. [heardNs]: when the glove sent
 * anything last, ready or not; without any, when the waiting began.
 */
internal fun <P : Any> videoNow(picture: P?, arrivedNs: Long, heardNs: Long, nowNs: Long): GloveVideo<P> {
    val age = nowNs - arrivedNs
    return when {
        picture != null && age <= STALE_NS -> GloveVideo.Live(picture, 0)
        picture != null && age <= LOST_NS -> GloveVideo.Live(picture, (age / 1_000_000_000).toInt())
        nowNs - heardNs > LOST_NS -> GloveVideo.Lost
        else -> GloveVideo.Waiting
    }
}

/**
 * [pictures] as they get ready, and in between how old the last one is getting. [arrivals]: when a picture arrived,
 * for every one the glove sends: the first ones can take a phone many seconds.
 */
fun <P : Any> watchVideo(pictures: Flow<P>, arrivals: Flow<Long>, arrivedNs: (P) -> Long): Flow<GloveVideo<P>> = channelFlow {
    val heard = AtomicLong(System.nanoTime())
    val last = AtomicReference<P>()
    fun now() = last.get().let { p -> videoNow(p, p?.let(arrivedNs) ?: 0, heard.get(), System.nanoTime()) }
    launch { arrivals.collect { heard.set(it) } }
    launch { pictures.collect { last.set(it); send(now()) } }
    while (true) {
        send(now())
        delay(500)
    }
}.distinctUntilChanged()

/** The place for a picture that is only fetched while it is [wanted] and the glove is connected; a short break only lets the last one age. */
fun <P : Any> DeviceRepository.gloveVideo(wanted: Flow<Boolean>, pictures: Flow<P>, arrivedNs: (P) -> Long): Flow<GloveVideo<P>> = channelFlow {
    combine(wanted, connection.lately()) { want, linked -> if (!want) GloveVideo.Hidden else if (!linked) GloveVideo.Waiting else null }
        .distinctUntilChanged().collectLatest { nothing ->
            if (nothing != null) send(nothing) else watchVideo(pictures, video.map { it.arrivedNs }, arrivedNs).collect { send(it) }
        }
}
