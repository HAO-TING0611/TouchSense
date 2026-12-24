package edu.saihs.touchsense.fusion

import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What the fused picture shows. */
enum class FusionMode {
    /** The camera picture, colored where the temperature is away from the surroundings. */
    OVERLAY,
    /** Temperature everywhere, with the edges the camera sees drawn over it. */
    THERMAL,
    /** Distance (log scale, 80 mm red to 4 m blue); borrowed depth is paler. */
    DEPTH,
    /** The camera picture alone. */
    RGB,
}

/** The settings of the PC version (pipeline.py, Options) that the app uses too, with the same defaults. */
class FusionOptions(
    /** Neighbouring zones whose depths differ by more than this ratio are two surfaces. */
    val edgeRatio: Double = 1.2,
    /** Three zones in a row are one slope when the second difference of 1/Z is within this share (0 = never). */
    val planar: Double = 0.15,
    /** Depth spreads between low-resolution pixels whose brightness differs by no more than this. */
    val tauFill: Float = 8f,
    /** σ of the brightness term of the upsampling, in grey levels. */
    val sigmaLum: Double = 12.0,
    /** σ of the depth term of the thermal upsampling, as a share of the distance. */
    val sigmaDepth: Double = 0.08,
    /** Where there is no distance the thermal image is placed as if this far away (mm). */
    val farMm: Float = 4000f,
    /** The same without a distance sensor: what is within reach has to be in the right place. */
    val reachMm: Float = 500f,
    val occlusion: Boolean = true,
    val occlusionTolerance: Double = 0.15,
    /** Thermal pixels that blend two surfaces take the temperature of the same surface nearby. */
    val unmix: Boolean = true,
    val mixedWeight: Float = 0.05f,
    /** Arrival times minus the calibrated delays give the sample times. */
    val timeComp: Boolean = true,
    /** Old distance and thermal samples are turned by what the camera did since. */
    val motionComp: Boolean = true,
    /** Color starts this far from the surrounding temperature and is full at [alphaHiC]. */
    val alphaLoC: Double = 3.0,
    val alphaHiC: Double = 10.0,
    val alphaMax: Double = 0.8,
    /** A thermal image this old starts to fade; at [fadeEndS] it is gone. */
    val fadeStartS: Double = 0.5,
    val fadeEndS: Double = 2.0,
)

/**
 * What the processor works out for one camera picture; the graphics chip does the rest per pixel
 * ([FusionShade] is the same step in Kotlin). Low-resolution data is row by row, 4 numbers per cell.
 */
class FusionFrame internal constructor(
    val width: Int, val height: Int, val lowW: Int, val lowH: Int,
    /** Blurred brightness of the picture without lens distortion, one byte per pixel: the guide of the upsampling. */
    val guide: ByteArray,
    /** Per cell: 1/Z x confidence, confidence, brightness (0-255), depth code (0-255). */
    val depthLow: FloatArray,
    /** Per cell: temperature x weight, weight, hidden from the thermal camera (0 or 1), depth borrowed (0 or 1). */
    val thermalLow: FloatArray,
    /** Median of the thermal image in °C; NaN when there is no thermal image. */
    val ambientC: Float,
    /** The temperatures at the two ends of the palette. */
    val paletteLoC: Double, val paletteHiC: Double,
    /** 1 = fresh thermal image, 0 = too old to show. */
    val fade: Double,
    /** How much older than the picture the distance and thermal samples are, in seconds; null without any. */
    val ageTofS: Double?, val ageThermalS: Double?,
    val options: FusionOptions,
    internal val tables: FusionShade.Tables,
    /** The 64 distance readings as points in front of the camera now: x, y, z in mm; z = 0 where nothing was measured. */
    val points: FloatArray? = null,
) {
    val hasThermal get() = !ambientC.isNaN()

    /** σ of the depth term in steps of the depth code. */
    val sigmaDepthCodes get() = options.sigmaDepth / (ln(6000.0 / 30.0) / 255.0)
}

/**
 * Fuses the camera picture with the 8x8 distances and the 32x24 temperatures: depth and temperature
 * end up on the camera's pixels. A port of tools/pc_vision/fusion (pipeline.py); the steps and formulas are
 * in ALGORITHM.md there. No Android classes, so the unit tests run it against the PC version's results.
 *
 * Give it every distance and thermal frame with [pushTof] and [pushThermal], and every camera picture with
 * [render]. Times are arrival times in seconds on one clock. Not thread-safe.
 */
class Fusion(
    val calib: FusionCalib, val width: Int = 640, val height: Int = 480, val options: FusionOptions = FusionOptions(),
    shifts: ShiftEstimator? = null,
) {
    val lowW = width / LOW_SCALE
    val lowH = height / LOW_SCALE
    private val kLow = calib.camera.intrinsics(lowW, lowH)
    private val xn = DoubleArray(lowW) { (it - kLow[2]) / kLow[0] }
    private val yn = DoubleArray(lowH) { (it - kLow[3]) / kLow[1] }
    private val undistort = if (calib.camera.distorted) Images.Undistort(calib.camera, width, height) else null
    private val shifts = shifts ?: PhaseCorrelation(lowW, lowH)
    private val track = MotionTrack(kLow[0], kLow[1])
    private val tofFilter = TofFilter()
    private val thermalFilter = ThermalFilter()
    private val tables = FusionShade.Tables(width, height, lowW, lowH, options)
    /** Length of every zone's ray (x, y, 1), for readings that are distances along the ray. */
    private val tofRays = if (!calib.tof.radial) null else DoubleArray(ZONES) {
        val x = (it % 8 - calib.tof.cx) / calib.tof.fx
        val y = (it / 8 - calib.tof.cy) / calib.tof.fy
        sqrt(x * x + y * y + 1.0)
    }

    private class TofSample(val t: Double, val zones: TofFilter.Zones)
    private class ThermalSample(val t: Double, val frame: FloatArray)
    private val tofs = ArrayDeque<TofSample>()
    private val thermals = ArrayDeque<ThermalSample>()

    init {
        require(width % LOW_SCALE == 0 && height % LOW_SCALE == 0 && lowW >= 8 && lowH >= 6) { "picture size $width x $height" }
    }

    private fun sampleTime(kind: String, t: Double) = if (options.timeComp) t - calib.latency(kind) else t

    /** [mm]: the 64 zones, row by row, 0 = nothing measured. */
    fun pushTof(mm: IntArray, t: Double) {
        val time = sampleTime("tof", t)
        // A reading along the ray becomes Z: divide by the length of the ray (x, y, 1).
        val z = FloatArray(ZONES) { if (tofRays == null) mm[it].toFloat() else (mm[it].toFloat().toDouble() / tofRays[it]).toFloat() }
        if (tofs.size == KEPT_TOF) tofs.removeFirst()
        tofs.addLast(TofSample(time, tofFilter.update(z, time)))
    }

    /** The distance sensor stopped: where things were says nothing about where they are now. */
    fun forgetTof() = tofs.clear()

    /** [celsius]: 32x24, row by row, NaN = unusable pixel. */
    fun pushThermal(celsius: FloatArray, t: Double) {
        if (thermals.size == KEPT_THERMAL) thermals.removeFirst()
        thermals.addLast(ThermalSample(sampleTime("thermal", t), thermalFilter.update(celsius)))
    }

    /**
     * [gray]: the camera picture's brightness (0-255), [width] x [height], row by row, as the lens delivers it.
     * [t]: when it arrived.
     */
    fun render(gray: ByteArray, t: Double): FusionFrame {
        val guide = Images.blur(undistort?.apply(gray) ?: gray, width, height)
        return fuse(guide, Images.shrink(guide, width, height, LOW_SCALE), t)
    }

    /** A camera picture that is not shown: only follows the camera's motion. [lumLow]: its low-resolution brightness. */
    internal fun follow(lumLow: ByteArray, t: Double) {
        track.add(sampleTime("rgb", t), shifts.next(FloatArray(lumLow.size) { (lumLow[it].toInt() and 0xFF).toFloat() }))
    }

    private fun fuse(guide: ByteArray, lumLow: ByteArray, t: Double): FusionFrame {
        val o = options
        val cells = lowW * lowH
        // 1. The newest distance and thermal samples that are not younger than the picture
        val tCam = sampleTime("rgb", t)
        follow(lumLow, t)
        val tof = tofs.lastOrNull { it.t <= tCam + 1e-6 } ?: tofs.firstOrNull()
        val thermal = thermals.lastOrNull { it.t <= tCam + 1e-6 } ?: thermals.firstOrNull()

        // 4-5. The 64 readings in the camera's view, as a low-resolution depth map
        val depthLow = FloatArray(cells * 4)
        val thermalLow = FloatArray(cells * 4)
        var points: FloatArray? = null
        for (i in 0 until cells) { depthLow[i * 4 + 2] = (lumLow[i].toInt() and 0xFF).toFloat(); thermalLow[i * 4 + 3] = 1f }
        if (tof != null) {
            val (yaw, pitch) = track.turned(tof.t)
            val motion = if (o.motionComp) Geometry.transposed(Geometry.rotation(yaw, pitch)) else null   // the frame then -> now
            val depth = DepthMap.build(calib.tof, tof.zones.z, tof.zones.measured, kLow, lowW, lowH, lumLow, motion, o.edgeRatio, o.tauFill, o.planar)
            for (i in 0 until cells) {
                depthLow[i * 4] = depth.inv[i] * depth.confidence[i]
                depthLow[i * 4 + 1] = depth.confidence[i]
                thermalLow[i * 4 + 3] = if (depth.borrowed[i]) 1f else 0f
            }
            points = points(tof.zones, motion)
        }
        var frame = FusionFrame(width, height, lowW, lowH, guide, depthLow, thermalLow, Float.NaN, 0.0, 0.0, 0.0, tof?.let { tCam - it.t }, null, o, tables, points)
        if (thermal == null) return frame

        // 6. Depth at the middle of every low-resolution cell, taken from the full-resolution map
        val shade = FusionShade(frame)
        val inv = FloatArray(cells) { shade.inverseDepth(it % lowW * LOW_SCALE + LOW_SCALE / 2, it / lowW * LOW_SCALE + LOW_SCALE / 2) }
        val code = IntArray(cells) { ThermalMap.depthCode(inv[it]) }
        for (i in 0 until cells) depthLow[i * 4 + 3] = code[i].toFloat()

        // 7-8. The thermal image on the low-resolution picture, hidden and mixed pixels
        val (yaw, pitch) = track.turned(thermal.t)
        val motion = if (o.motionComp) Geometry.rotation(yaw, pitch) else null                           // the frame now -> then
        val reg = ThermalMap.register(calib.thermal, thermal.frame, inv, xn, yn, lowW, lowH, motion, if (tof == null) o.reachMm else o.farMm, o.occlusion, o.occlusionTolerance)
        val weight = FloatArray(cells) { if (!reg.visible[it]) 0f else if (reg.mixed[it]) o.mixedWeight else 1f }
        val temp = FloatArray(cells) { if (reg.visible[it]) reg.temp[it] else 0f }
        if (o.unmix && reg.mixed.any { it }) {
            val (sumT, sumC) = ThermalMap.unmix(FloatArray(cells) { temp[it] * weight[it] }, weight, lumLow, code, shade.lutLum, shade.lutDepth, lowW, lowH)
            for (i in 0 until cells) {
                val found = sumC[i] > 1e-6f
                if (found) temp[i] = sumT[i] / sumC[i]
                weight[i] = if (found && reg.visible[i]) 1f else 0f
            }
        }
        for (i in 0 until cells) {
            thermalLow[i * 4] = temp[i] * weight[i]
            thermalLow[i * 4 + 1] = weight[i]
            thermalLow[i * 4 + 2] = if (reg.inside[i] && !reg.visible[i]) 1f else 0f
        }

        // 9. Color scale: it follows this thermal image, but covers at least 5 °C below and 10 °C above the
        //    surroundings, or noise would turn into colors. An old thermal image fades; so does one from before
        //    a turn of more than 2 thermal pixels when the turn is not compensated.
        val sorted = thermal.frame.sortedArray()
        val ambient = if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2f
        val age = tCam - thermal.t
        var fade = (1 - (age - o.fadeStartS) / (o.fadeEndS - o.fadeStartS)).coerceIn(0.0, 1.0)
        if (!o.motionComp) fade *= (1 - (Math.toDegrees(hypot(yaw, pitch)) / Geometry.CELL_DEG - 2) / 4).coerceIn(0.35, 1.0)
        frame = FusionFrame(
            width, height, lowW, lowH, guide, depthLow, thermalLow, ambient,
            min(sorted.first().toDouble(), ambient - 5.0), max(sorted.last().toDouble(), ambient + 10.0), fade, frame.ageTofS, age, o, tables, points,
        )
        return frame
    }

    private fun points(zones: TofFilter.Zones, motion: DoubleArray?): FloatArray {
        val tof = calib.tof
        val out = FloatArray(ZONES * 3)
        val p = DoubleArray(3)
        for (i in 0 until ZONES) {
            if (!zones.measured[i]) continue
            val z = zones.z[i].toDouble()
            Geometry.apply(tof.r, (i % 8 - tof.cx) / tof.fx * z, (i / 8 - tof.cy) / tof.fy * z, z, p)
            for (k in 0..2) p[k] += tof.t[k]
            if (motion != null) p.copyOf().let { Geometry.apply(motion, it[0], it[1], it[2], p) }
            if (p[2] > 1) for (k in 0..2) out[i * 3 + k] = p[k].toFloat()
        }
        return out
    }

    companion object {
        /** The low-resolution maps are the picture divided by this (640x480 gives 80x60). */
        const val LOW_SCALE = 8
        private const val ZONES = 64
        private const val KEPT_TOF = 40
        private const val KEPT_THERMAL = 20

        /** Weight by the difference of two 0-255 values: exp(−d² / 2σ²). */
        internal fun rangeTable(sigma: Double): FloatArray {
            val scale = (2 * sigma * sigma).toFloat()
            return FloatArray(256) { exp((-(it.toFloat() * it.toFloat()) / scale).toDouble()).toFloat() }
        }
    }
}
