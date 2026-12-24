package edu.saihs.touchsense.ui.glove

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import edu.saihs.touchsense.model.Motor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** A place in the model in mm: [x] to the little finger, [y] to the fingertips, [z] up from the back of the hand. */
data class P3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: P3) = P3(x + o.x, y + o.y, z + o.z)
    operator fun times(k: Float) = P3(x * k, y * k, z * k)
}

/**
 * The glove's CAD model as lines, made by tools/glove_model/build_model.py, which also explains the file. The buffers
 * go to the graphics chip as they are.
 */
class GloveModel(file: ByteArray) {
    /** [count] things from [first] on. */
    class Stretch(val first: Int, val count: Int)

    /** One body of the glove. [move]: where it goes when the glove is taken apart. [low] and [high]: the box around it. */
    class Piece(val id: String, val move: P3, val low: P3, val high: P3, val firstVertex: Int, val corners: Stretch, val edges: Stretch, val curves: Stretch) {
        val middle get() = (low + high) * 0.5f
    }

    val pieces: List<Piece>
    /** Three shorts in 1/100 mm each. */
    val vertices: ByteBuffer
    /** Three unsigned shorts per triangle, counted from [Piece.firstVertex]. */
    val corners: ByteBuffer
    /** Two ends (3 shorts each), then how large the thing is that the line belongs to (unsigned short, 1/100 mm), 16 bytes in all. */
    val edges: ByteBuffer
    /** Triangles of curved faces, for the outline: 3 x 3 shorts, 3 x 3 signed bytes of normals, 1 byte unused, the size as above: 30 bytes. */
    val curves: ByteBuffer

    init {
        val b = ByteBuffer.allocateDirect(file.size).order(ByteOrder.LITTLE_ENDIAN).put(file)
        b.position(0)
        require(b.getInt() == MAGIC) { "not a glove model" }
        val (count, nVertices, nCorners, nEdges) = List(4) { b.getInt() }
        val nCurves = b.getInt()
        pieces = List(count) {
            val id = ByteArray(12).also { b.get(it) }.takeWhile { it != 0.toByte() }.toByteArray().decodeToString()
            fun point() = P3(b.getFloat(), b.getFloat(), b.getFloat())
            fun stretch() = Stretch(b.getInt(), b.getInt())
            Piece(id, point(), point(), point(), b.getInt(), stretch(), stretch(), stretch())
        }
        fun block(bytes: Int): ByteBuffer {
            val part = b.slice(b.position(), bytes).order(ByteOrder.LITTLE_ENDIAN)
            b.position(b.position() + (bytes + 3) / 4 * 4)
            return part
        }
        vertices = block(nVertices * 6)
        corners = block(nCorners * 2)
        edges = block(nEdges * EDGE)
        curves = block(nCurves * CURVE)
    }

    private val byPart = Part.entries.associateWith { part -> pieces.filter { it.id in part.pieces } }

    /** The pieces that a part is made of. */
    fun piecesOf(part: Part) = byPart.getValue(part)

    companion object {
        const val EDGE = 16
        const val CURVE = 30
        private const val MAGIC = 0x32475354     // "TSG2"
    }
}

/**
 * From where the model is seen: [yaw] around it (0: from the fingertips, to the thumb's side below) and [pitch] from
 * above, in degrees. [span] mm fit in the smaller side of the view; [at] is in its middle.
 */
data class Look(val yaw: Float, val pitch: Float, val span: Float, val at: P3)

/** Turns places in the model into places on a view of [width] x [height] pixels. */
class ModelCamera(look: Look, private val width: Float, private val height: Float) {
    /** Column by column, as OpenGL wants them. */
    val view = FloatArray(16)
    val projection = FloatArray(16)
    /** Pixels per mm around [Look.at]. */
    val scale = min(width, height) / look.span

    init {
        val cy = cos(look.yaw * RAD)
        val sy = sin(look.yaw * RAD)
        val cp = cos(look.pitch * RAD)
        val sp = sin(look.pitch * RAD)
        // To the camera, to its right and up.
        val b = P3(sy * cp, cy * cp, sp)
        val r = P3(-cy, sy, 0f)
        val u = P3(b.y * r.z - b.z * r.y, b.z * r.x - b.x * r.z, b.x * r.y - b.y * r.x)
        val away = look.span / 2 / tan(FIELD / 2)
        val eye = look.at + b * away
        for ((i, axis) in listOf(r, u, b).withIndex()) {
            view[i] = axis.x
            view[4 + i] = axis.y
            view[8 + i] = axis.z
            view[12 + i] = -(axis.x * eye.x + axis.y * eye.y + axis.z * eye.z)
        }
        view[15] = 1f
        val near = max(away - 420, 10f)
        val far = away + 520
        val k = min(width, height) / tan(FIELD / 2)
        projection[0] = k / width
        projection[5] = k / height
        projection[10] = (far + near) / (near - far)
        projection[11] = -1f
        projection[14] = 2 * far * near / (near - far)
    }

    private fun along(axis: Int, p: P3) = view[axis] * p.x + view[4 + axis] * p.y + view[8 + axis] * p.z + view[12 + axis]

    /** How far [p] is from the eye, in mm. */
    fun depth(p: P3) = -along(2, p)

    fun place(p: P3): Offset {
        val w = depth(p)
        return Offset((along(0, p) * projection[0] / w + 1) / 2 * width, (1 - along(1, p) * projection[5] / w) / 2 * height)
    }

    /** The smallest upright rectangle around a piece that has gone [open] (0-1) of its way. */
    fun box(piece: GloveModel.Piece, open: Float): Rect {
        val at = corners(piece.low + piece.move * open, piece.high + piece.move * open)
        return Rect(at.minOf { it.x }, at.minOf { it.y }, at.maxOf { it.x }, at.maxOf { it.y })
    }

    /** Places on a piece, a little inside the corners of the box around it. */
    fun spots(piece: GloveModel.Piece, open: Float): List<Offset> {
        val middle = piece.middle + piece.move * open
        val half = (piece.high + piece.low * -1f) * (0.5f * INSIDE)
        return corners(middle + half * -1f, middle + half)
    }

    /** Where the corners of the box from [low] to [high] are on the view. */
    private fun corners(low: P3, high: P3) = List(8) { i -> place(P3(if (i and 1 == 0) low.x else high.x, if (i and 2 == 0) low.y else high.y, if (i and 4 == 0) low.z else high.z)) }

    private companion object {
        const val INSIDE = 0.7f
        const val RAD = (PI / 180).toFloat()
        /** A long lens: the glove looks drawn, not photographed from close up. */
        const val FIELD = 22 * RAD
    }
}

/** What of the model a [Part] is; empty for one that this model doesn't have. */
val Part.pieces: List<String>
    get() = when (this) {
        Part.BATTERY -> listOf("cell", "guard")
        Part.THERMAL -> listOf("thermal")
        Part.DISTANCE -> listOf("distance")
        Part.CAMERA -> listOf("camera")
        Part.MOTORS -> Motor.entries.flatMap { it.pieces }
        Part.BOARD -> listOf("board", "devkit")
        Part.DISPLAY -> emptyList()
    }

/** The motor itself, then the holder around it. */
val Motor.pieces: List<String>
    get() = when (this) {
        Motor.LEFT -> listOf("motor_l", "pod_l")
        Motor.FRONT -> listOf("motor_f", "pod_f")
        Motor.RIGHT -> listOf("motor_r", "pod_r")
        Motor.BACK -> listOf("motor_b", "pod_b")
    }

/** The parts that can be chosen on the model. */
val CHOICES = listOf(Part.BATTERY, Part.THERMAL, Part.DISTANCE, Part.CAMERA, Part.MOTORS, Part.BOARD)

/** The whole glove, as on the renders of the design: from the front, a little from the thumb's side. */
val WHOLE_GLOVE = Look(-37f, 34f, 232f, P3(-2f, 26f, 38f))

/** The closed glove from closer up, and all of it when it is taken apart, from nearly the same side. */
val GLOVE_CLOSED = Look(-40f, 30f, 190f, P3(4f, 28f, 40f))
val GLOVE_APART = Look(-46f, 24f, 200f, P3(14f, 61f, 61f))

/** The hand with the glove as its owner sees it, fingers up. */
val FROM_THE_ARM = Look(188f, 66f, 176f, P3(-1f, 74f, 30f))

/** The best view of [part] when the glove is taken apart. */
fun GloveModel.lookAt(part: Part): Look {
    val own = piecesOf(part)
    val low = own.map { it.low + it.move }
    val high = own.map { it.high + it.move }
    val middle = P3((low.minOf { it.x } + high.maxOf { it.x }) / 2, (low.minOf { it.y } + high.maxOf { it.y }) / 2, (low.minOf { it.z } + high.maxOf { it.z }) / 2)
    return when (part) {
        Part.BATTERY -> Look(-58f, 30f, 116f, middle)
        Part.THERMAL -> Look(-24f, 16f, 72f, middle)
        Part.DISTANCE -> Look(-24f, 16f, 76f, middle)
        Part.CAMERA -> Look(-32f, 16f, 60f, middle)
        // From below: they sit under the glove.
        Part.MOTORS -> Look(-30f, -38f, 142f, middle)
        else -> Look(-40f, 42f, 126f, middle)
    }
}

/** Which part a finger at [at] means: the frontmost one under it, or the closest within [slack] pixels. */
fun GloveModel.partAt(at: Offset, camera: ModelCamera, open: Float, slack: Float): Part? =
    CHOICES.flatMap { part -> piecesOf(part).map { part to it } }
        .mapNotNull { (part, piece) ->
            val box = camera.box(piece, open)
            val away = Offset(max(0f, max(box.left - at.x, at.x - box.right)), max(0f, max(box.top - at.y, at.y - box.bottom))).getDistance()
            if (away > slack) null else Triple(part, away, camera.depth(piece.middle + piece.move * open))
        }.minWithOrNull(compareBy({ it.second }, { it.third }))?.first
