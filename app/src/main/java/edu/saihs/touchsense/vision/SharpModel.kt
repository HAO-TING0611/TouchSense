package edu.saihs.touchsense.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import edu.saihs.touchsense.model.Box
import edu.saihs.touchsense.model.Hazard
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * The project's own model (assets/sharp.onnx), run on the phone's processor.
 * Made with tools/pc_vision/train/export_app.py.
 */
class SharpModel(assets: AssetManager) : SharpEyes {
    private val kinds: List<Kind> = assets.open("sharp_classes.txt").bufferedReader().useLines { lines -> lines.filter { it.isNotBlank() }.map(::Kind).toList() }
    private val hazards: List<Hazard?> = kinds.map { it.hazard }
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession = assets.openFd("sharp.onnx").use { fd ->
        val file = FileInputStream(fd.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length)
        OrtSession.SessionOptions().use { options ->
            // Leaves a core for the screen, and waiting threads sleep: faster in the emulator and easier on the battery.
            options.setIntraOpNumThreads((Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 4))
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            env.createSession(file, options)
        }
    }
    private val input = ByteBuffer.allocateDirect(3 * SIZE * SIZE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val square = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixels = IntArray(SIZE * SIZE)
    private val values = FloatArray(3 * SIZE * SIZE)
    private val view = ViewCheck()

    private var secondHalf = false
    /** What a slow phone saw in the other two directions, one picture ago. */
    private var otherHalf = emptyList<Found>()
    private var otherHalfNs = 0L

    override fun look(picture: SharpVision.Picture, keep: Boolean): Look {
        val started = SystemClock.elapsedRealtime()
        val bitmap = picture.bitmap ?: return Look.Unreadable
        // The model takes a square: scale the picture to fit, gray around it.
        val scale = SIZE.toFloat() / maxOf(bitmap.width, bitmap.height)
        val w = bitmap.width * scale
        val h = bitmap.height * scale
        val area = RectF((SIZE - w) / 2, (SIZE - h) / 2, (SIZE + w) / 2, (SIZE + h) / 2)
        Canvas(square).apply {
            drawColor(Color.rgb(114, 114, 114))
            drawBitmap(bitmap, null, area, paint)
        }
        if (!keep) bitmap.recycle()
        square.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE)
        if (!view.clear(brightness(area))) return Look.TooDark

        // A fast phone looks in all four directions. A slow one looks in two and takes the other two in the next
        // picture: the glove warns when 2 of the last 3 results show something sharp, so every other one is enough.
        secondHalf = !secondHalf
        val halves = if (secondHalf) listOf(SIDEWAYS, UPRIGHT) else listOf(UPRIGHT, SIDEWAYS)
        val first = halves[0].flatMap { inPicture(it, area) }
        val fast = SystemClock.elapsedRealtime() - started <= HALF_MS
        val found = if (fast) first + halves[1].flatMap { inPicture(it, area) } else first
        // Only for the screen: the picture before still tells what is there in the directions left out this time, unless
        // nobody has looked for a while.
        val shown = if (fast || picture.arrivedNs - otherHalfNs > OTHER_HALF_NS) found else found + otherHalf
        otherHalf = first
        otherHalfNs = picture.arrivedNs
        return Look.Clear(sharpOnly(found, hazards), dropRepeats(shown, 0.5f).map { f -> kinds[f.kind].let { Recognized(it.thing, it.hazard, it.body, f.confidence, f.box) } })
    }

    private fun run(turn: Turn): List<Found> {
        // Red, green and blue one after another, 0-1. In a turned square the next column and the next row are fixed steps away.
        val start = turn.source(0, 0, SIZE)
        val nextColumn = turn.source(1, 0, SIZE) - start
        val nextRow = turn.source(0, 1, SIZE) - start
        for (row in 0 until SIZE) {
            var from = start + row * nextRow
            for (i in row * SIZE until (row + 1) * SIZE) {
                val p = pixels[from]
                values[i] = (p shr 16 and 0xFF) / 255f
                values[SIZE * SIZE + i] = (p shr 8 and 0xFF) / 255f
                values[2 * SIZE * SIZE + i] = (p and 0xFF) / 255f
                from += nextColumn
            }
        }
        input.clear()
        input.put(values)
        input.rewind()
        OnnxTensor.createTensor(env, input, longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            session.run(mapOf("image" to tensor)).use { result ->
                val output = result[0] as OnnxTensor
                // floatBuffer is a copy already, as large as the output.
                return readOutput(output.floatBuffer.array(), output.info.shape[2].toInt(), SIZE)
            }
        }
    }

    /** What is seen in one direction, with boxes in the picture (0-1) instead of the square around it. */
    private fun inPicture(turn: Turn, area: RectF): List<Found> {
        fun x(v: Float) = ((v * SIZE - area.left) / area.width()).coerceIn(0f, 1f)
        fun y(v: Float) = ((v * SIZE - area.top) / area.height()).coerceIn(0f, 1f)
        return run(turn).map { f -> f.copy(box = turn.back(f.box).let { Box(x(it.left), y(it.top), x(it.right), y(it.bottom)) }) }
    }

    /** The picture as 80x60 gray values, each the average of its part. */
    private fun brightness(area: RectF): FloatArray = FloatArray(80 * 60) { i ->
        val x0 = (area.left + area.width() * (i % 80) / 80).toInt()
        val y0 = (area.top + area.height() * (i / 80) / 60).toInt()
        val x1 = maxOf(x0 + 1, (area.left + area.width() * (i % 80 + 1) / 80).toInt())
        val y1 = maxOf(y0 + 1, (area.top + area.height() * (i / 80 + 1) / 60).toInt())
        var sum = 0f
        for (y in y0 until y1) for (x in x0 until x1) {
            val p = pixels[y * SIZE + x]
            sum += 0.299f * (p shr 16 and 0xFF) + 0.587f * (p shr 8 and 0xFF) + 0.114f * (p and 0xFF)
        }
        sum / ((x1 - x0) * (y1 - y0))
    }

    override fun close() {
        session.close()
        square.recycle()
    }

    private companion object {
        const val SIZE = 416
        val UPRIGHT = listOf(Turn.NONE, Turn.HALF)
        val SIDEWAYS = listOf(Turn.RIGHT, Turn.LEFT)
        /** Twice this leaves room for sending: the glove calls a result old after 500 ms. */
        const val HALF_MS = 150L
        /** More than the second between two looks while only Home shows the names. */
        const val OTHER_HALF_NS = 1_500_000_000L
    }
}
