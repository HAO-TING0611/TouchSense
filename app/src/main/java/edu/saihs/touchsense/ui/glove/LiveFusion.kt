package edu.saihs.touchsense.ui.glove

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.toArgb
import edu.saihs.touchsense.fusion.Fusion
import edu.saihs.touchsense.fusion.FusionCalib
import edu.saihs.touchsense.fusion.FusionFrame
import edu.saihs.touchsense.fusion.Images
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.model.GloveFunction
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.scene.HeatLevels
import edu.saihs.touchsense.scene.HeatMap
import edu.saihs.touchsense.scene.Scene
import edu.saihs.touchsense.scene.SceneFinder
import edu.saihs.touchsense.scene.SceneSettings
import edu.saihs.touchsense.ui.theme.LightExtendedColors
import edu.saihs.touchsense.vision.SharpVision
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/** The calibration the pictures are fused with. */
class FusionCalibration(
    val calib: FusionCalib,
    /** There is a calibration file on the phone, but it can't be used: [calib] is the bundled one. */
    val unreadable: Boolean,
)

/**
 * A calibration made with the PC tools (tools/pc_vision/fusion) comes first; otherwise the bundled one. It belongs in
 * the app's folder on the shared storage, which a computer can reach by cable (docs/app-link.md).
 */
fun loadFusionCalibration(context: Context): FusionCalibration {
    val bundled = { FusionCalib.parse(context.assets.open(CALIB_FILE).bufferedReader().use { it.readText() }) }
    val own = listOfNotNull(context.getExternalFilesDir(null), context.filesDir).map { File(it, CALIB_FILE) }.firstOrNull { it.exists() }
        ?: return FusionCalibration(bundled(), false)
    return try {
        FusionCalibration(FusionCalib.parse(own.readText()), false)
    } catch (e: IllegalArgumentException) {
        FusionCalibration(bundled(), true)
    } catch (e: IOException) {
        FusionCalibration(bundled(), true)
    }
}

private const val CALIB_FILE = "fusion_calib.json"

/** For the developer: how much older than the picture the data under it is, and what the phone needed for it. */
class Work(val tofAgeMs: Int?, val thermalAgeMs: Int?, val recognitionMs: Int?, val fusionMs: Int, val markMs: Int?, val fps: Float)

/** One camera picture with what is marked on it. */
class MarkedPicture(
    /** As the camera sent it, with its lens distortion; [scene] is without. */
    val bitmap: Bitmap,
    val scene: Scene,
    /** The dangerous temperatures as see-through colors, to lay over the picture; null when there are none. */
    val tint: Bitmap?,
    /** When it arrived (System.nanoTime). */
    val arrivedNs: Long,
    val work: Work,
)

/** One camera picture with everything the processor worked out for it, ready for the graphics chip. */
class FusionPicture(
    val frame: FusionFrame,
    /** Red, green, blue of the camera picture, and in the fourth byte [FusionFrame.guide]. */
    val rgba: ByteArray,
    val arrivedNs: Long,
    val work: Work,
)

/**
 * Fuses the camera's pictures with the newest distance and thermal data, only while a screen collects the result.
 * The pictures come from the connection the sharp-object recognition uses, and so do the names of things: the
 * recognition runs once per picture, whatever it is for.
 */
class LiveFusion(private val repo: DeviceRepository, val calibration: FusionCalibration) {
    /**
     * Pictures with their marks, one every [everyMs] at most. When the recognition only runs for the screen, it looks
     * for things every [lookMs].
     */
    fun marked(everyMs: Long, lookMs: Long): Flow<MarkedPicture> {
        val finder = SceneFinder(calibration.calib)
        return fuse(repo.views(lookMs), everyMs, { it.picture }) { view, one ->
            val start = System.nanoTime()
            val marked = finder.find(one.frame, view.seen, one.thermal, settings(), one.arrivedNs / 1e9)
            val tint = marked.heat?.takeIf { it.marks.isNotEmpty() }?.let(::tint)
            MarkedPicture(one.bitmap, marked.scene, tint, one.arrivedNs, one.work(view.ms, ms(start)))
        }
    }

    /** Every picture with its distances and temperatures, for [FusionRenderer]. */
    fun fused(): Flow<FusionPicture> {
        val buffers = arrayOfNulls<ByteArray>(5)    // the ones before may still wait for the screen or be read by the renderer
        var count = 0
        return fuse(repo.video, 0, { it }) { _, one ->
            val i = count++ % buffers.size
            val rgba = buffers[i]?.takeIf { it.size == one.argb.size * 4 } ?: ByteArray(one.argb.size * 4).also { buffers[i] = it }
            for (k in one.argb.indices) {
                val c = one.argb[k]
                rgba[k * 4] = (c shr 16).toByte()
                rgba[k * 4 + 1] = (c shr 8).toByte()
                rgba[k * 4 + 2] = c.toByte()
                rgba[k * 4 + 3] = one.frame.guide[k]
            }
            FusionPicture(one.frame, rgba, one.arrivedNs, one.work(null, null))
        }
    }

    /** What is switched on, and the glove's own limits, now. */
    private fun settings(): SceneSettings {
        val on = repo.functions.value.orEmpty()
        val levels = repo.status.value?.let { HeatLevels(it.triggerC, it.warningC, it.criticalC, it.coldC) }
        return SceneSettings(
            temperature = GloveFunction.TEMPERATURE in on && levels != null, grasp = GloveFunction.GRASP in on, sharp = GloveFunction.SHARP in on,
            levels ?: HeatLevels(100f, 100f, 100f, 0f), repo.sharpLimit,
        )
    }

    /** One fused picture on its way to the screen. */
    private class One(
        val bitmap: Bitmap, val argb: IntArray, val frame: FusionFrame, val thermal: FloatArray?, val arrivedNs: Long, private val ms: Int, private val fps: Float,
    ) {
        fun work(recognitionMs: Int?, markMs: Int?) =
            Work(frame.ageTofS?.let { (it * 1000).toInt() }, frame.ageThermalS?.let { (it * 1000).toInt() }, recognitionMs, ms, markMs, fps)
    }

    private fun <P, R> fuse(source: Flow<P>, everyMs: Long, picture: (P) -> SharpVision.Picture, use: (P, One) -> R): Flow<R> = channelFlow {
        val calib = calibration.calib
        var fusion = Fusion(calib)
        var argb = IntArray(0)
        var gray = ByteArray(0)
        var thermal: FloatArray? = null
        var last = 0L
        var fps = 0f

        // Distance and thermal data get their time on other threads: on the worker they would wait until a picture is
        // done, look younger than the next picture and be left out.
        val samples = Channel<(Fusion) -> Unit>(64, BufferOverflow.DROP_OLDEST)
        launch(Dispatchers.Default) {
            repo.distance.collect { d ->
                val t = System.nanoTime() / 1e9
                samples.send { if (d != null) it.pushTof(d.zones, t) else it.forgetTof() }
            }
        }
        launch(Dispatchers.Default) {
            repo.thermal.collect { heat ->
                val t = System.nanoTime() / 1e9
                val c = heat?.celsius()
                samples.send { if (c != null) it.pushThermal(c, t); thermal = c }
            }
        }
        source.collect { item ->
            val p = picture(item)
            // A little early is on time: the pictures don't come at an even pace.
            if (p.arrivedNs - last < everyMs * 900_000) return@collect
            val start = System.nanoTime()
            val bitmap = BitmapFactory.decodeByteArray(p.frame.jpeg, 0, p.frame.jpeg.size) ?: return@collect
            val w = bitmap.width
            val h = bitmap.height
            if (w % Fusion.LOW_SCALE != 0 || h % Fusion.LOW_SCALE != 0 || w < 64 || h < 48) return@collect
            if (w != fusion.width || h != fusion.height) fusion = Fusion(calib, w, h)
            if (argb.size != w * h) { argb = IntArray(w * h); gray = ByteArray(w * h) }
            bitmap.getPixels(argb, 0, w, 0, 0, w, h)
            Images.gray(argb, gray)
            while (true) (samples.tryReceive().getOrNull() ?: break)(fusion)
            val frame = fusion.render(gray, p.arrivedNs / 1e9)
            if (last != 0L) (1e9f / (p.arrivedNs - last)).let { fps = if (fps == 0f) it else fps * 0.8f + it * 0.2f }
            last = p.arrivedNs
            send(use(item, One(bitmap, argb, frame, thermal, p.arrivedNs, ms(start), fps)))
        }
    }.conflate().flowOn(Dispatchers.Default.limitedParallelism(1))     // the fusion keeps state between the three kinds of data

    private fun ms(since: Long) = ((System.nanoTime() - since) / 1_000_000).toInt()

    private fun tint(m: HeatMap) = Bitmap.createBitmap(IntArray(m.levels.size) { TINTS[m.levels[it].toInt()] }, m.width, m.height, Bitmap.Config.ARGB_8888)

    private companion object {
        /** By 1 + the severity's code, as in [HeatMap.levels]. The picture still has to show through. */
        val TINTS = IntArray(Severity.entries.size + 1) { i ->
            if (i == 0) 0 else Severity.fromCode(i - 1)?.let { LightExtendedColors.severity(it).accent.copy(alpha = 0.42f).toArgb() } ?: 0
        }
    }
}
