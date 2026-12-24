package edu.saihs.touchsense.ui.glove

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.tween
import androidx.compose.foundation.AndroidEmbeddedExternalSurface
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.TouchSenseApp
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.theme.AppTheme
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.ExperimentalCoroutinesApi

/** Reads the glove's model, 1.7 MB. */
fun loadGloveModel(context: Context): Result<GloveModel> =
    runCatching { GloveModel(context.resources.openRawResource(R.raw.glove).use { it.readBytes() }) }.onFailure { Log.e(TAG, "model", it) }

/** The app's one model of the glove, read in the background; null as long as that lasts, but only the first time. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun rememberGloveModel(): Result<GloveModel>? {
    val model = (LocalContext.current.applicationContext as TouchSenseApp).container.gloveModel
    return produceState(if (model.isCompleted) model.getCompleted() else null) { value = model.await() }.value
}

private const val TAG = "GloveViewer"

/** The model in the app's own colors. [alive]: false for a glove that nobody hears from. */
@Composable
fun modelColors(alive: Boolean = true): ModelColors {
    val c = MaterialTheme.colorScheme
    val card = c.surfaceContainerLowest
    val dark = card.luminance() < 0.5f
    return ModelColors(
        ground = card, shade = if (dark) Color(0xFF0E242E) else Color(0xFFDDE6E9), ink = if (alive) c.onSurface else lerp(card, c.onSurface, 0.42f),
        tone = if (alive) c.primaryContainer else card, toneShade = if (!alive) card else if (dark) Color(0xFF16454F) else Color(0xFFAFD6D9),
        busy = c.primary, bad = AppTheme.extended.critical.line, badTone = AppTheme.extended.critical.container, dark,
    )
}

/** Draws what [scene] says on a thread of its own, and again only when that changes: a model at rest costs nothing. */
@Composable
fun ModelView(model: GloveModel, scene: () -> ModelScene, onFailed: () -> Unit, modifier: Modifier = Modifier) {
    val now by rememberUpdatedState(scene)
    val failed by rememberUpdatedState(onFailed)
    AndroidEmbeddedExternalSurface(modifier, isOpaque = true) {
        onSurface { surface, width, height ->
            val pen = ModelThread(surface, model, width, height) { failed() }
            surface.onChanged { w, h -> pen.size(w, h) }
            surface.onDestroyed { pen.close() }
            snapshotFlow { now() }.collect(pen::show)
        }
    }
}

private class ModelThread(private val surface: Surface, private val model: GloveModel, private var width: Int, private var height: Int, private val onFailed: () -> Unit) {
    private val thread = HandlerThread("glove model").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var scene: ModelScene? = null
    private var window: GlWindow? = null
    private var painter: GlovePainter? = null
    private var failed = false

    private val draw = Runnable {
        val s = scene
        if (s != null && !failed) try {
            val w = window ?: GlWindow(surface).also { window = it }
            val p = painter ?: GlovePainter(model).also { painter = it }
            p.draw(s, width, height)
            w.show()
        } catch (e: RuntimeException) {
            Log.e(TAG, "can't draw", e)
            failed = true
            Handler(Looper.getMainLooper()).post(onFailed)
        }
    }

    /** Only the newest scene counts: what the thread had no time for is left out. */
    fun show(s: ModelScene) {
        scene = s
        handler.removeCallbacks(draw)
        handler.post(draw)
    }

    fun size(w: Int, h: Int) {
        handler.post { width = w; height = h }
        // The first picture after a change still has the old size.
        repeat(2) { handler.post(draw) }
    }

    /** Returns when nothing uses the surface any more. */
    fun close() {
        scene = null
        handler.post { window?.close(); window = null }
        thread.quitSafely()
        thread.join()
    }
}

// ---------------------------------------------------------------- Moving from one part to the next

/** Where one stands before the model, and what of it stands out. */
@Stable
class Stage(private val model: GloveModel) {
    private class Pose(val look: Look, val open: Float, val lifted: Map<Part, Float>)

    private var from by mutableStateOf(Pose(WHOLE_GLOVE, 0f, emptyMap()))
    private var to by mutableStateOf(from)
    /** 0-1 on the way between the two. */
    private val way = Animatable(1f)
    private var turned by mutableFloatStateOf(0f)

    /** Takes [part] out and goes to it; null: puts everything together again. Without the phone's animations it is there at once. */
    suspend fun show(part: Part?) {
        val goal = Pose(if (part == null) WHOLE_GLOVE else model.lookAt(part), if (part == null) 0f else 1f, if (part == null) emptyMap() else mapOf(part to 1f))
        if (goal.look == to.look && turned == 0f) return
        val here = now()
        // The short way round.
        val yaw = goal.look.yaw + ((here.look.yaw - goal.look.yaw + 180).mod(360f) - 180)
        from = Pose(here.look.copy(yaw = yaw), here.open, here.lifted)
        to = goal
        turned = 0f
        way.snapTo(0f)
        way.animateTo(1f, tween(if (part == null) 900 else 1_150, easing = LinearEasing))
    }

    fun turn(degrees: Float) { turned += degrees }

    /** 1 when the way is done, and shortly before that already a little: then there is something to read. */
    val arrived: Float get() = smooth(0.8f, 1f, way.value)

    private fun now(): Pose {
        val t = way.value
        val a = from.look
        val b = to.look
        val k = EaseInOutCubic.transform(t)
        // From one part to another a step back shows where both are.
        val back = if (from.open > 0.5f && to.open > 0.5f) 1 + 0.45f * sin(PI.toFloat() * k) else 1f
        val look = mix(a, b, k).let { it.copy(yaw = it.yaw + turned, span = it.span * back) }
        // First it opens, then the part lights up; the other way round, first the light goes out.
        val open = mix(from.open, to.open, if (to.open > from.open) EaseInOutCubic.transform(min(1f, t / 0.65f)) else EaseInOutCubic.transform(max(0f, (t - 0.15f) / 0.85f)))
        val lifted = (from.lifted.keys + to.lifted.keys).associateWith {
            max((from.lifted[it] ?: 0f) * (1 - smooth(0f, 0.4f, t)), (to.lifted[it] ?: 0f) * smooth(0.4f, 0.85f, t))
        }.filterValues { it > 0 }
        return Pose(look, open, lifted)
    }

    fun scene(colors: ModelColors, density: Float, broken: Set<Part>, busy: Set<String>): ModelScene {
        val p = now()
        // What is broken shows through the case, unless another part is looked at.
        val dim = p.lifted.values.sum().coerceAtMost(1f)
        val through = broken.filter { it.pieces.isNotEmpty() && it !in p.lifted }.associateWith { 1 - dim }
        return ModelScene(p.look, colors, density, p.open, through + p.lifted, dim, broken, busy)
    }

    /** The camera on that view, and how far everything is apart. */
    fun camera(size: Size) = ModelCamera(now().look, size.width, size.height)
    val open: Float get() = now().open

    /** Which part a finger at [at] means, on a view of [width] x [height] pixels. */
    fun partAt(at: Offset, width: Float, height: Float, slack: Float): Part? = now().let { model.partAt(at, ModelCamera(it.look, width, height), it.open, slack) }

    /** Where [part] is on that view: a box for each of its pieces. */
    fun boxes(part: Part, width: Float, height: Float): List<Rect> = now().let { p ->
        val camera = ModelCamera(p.look, width, height)
        model.piecesOf(part).map { camera.box(it, p.open) }
    }

    /** Places on these pieces, on that view. */
    fun spots(pieces: Collection<String>, width: Float, height: Float): List<Offset> = now().let { p ->
        val camera = ModelCamera(p.look, width, height)
        model.pieces.filter { it.id in pieces }.flatMap { camera.spots(it, p.open) }
    }
}

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/** [t] of the way from one view to another. */
fun mix(a: Look, b: Look, t: Float) = Look(
    mix(a.yaw, b.yaw, t), mix(a.pitch, b.pitch, t), exp(mix(ln(a.span), ln(b.span), t)),
    P3(mix(a.at.x, b.at.x, t), mix(a.at.y, b.at.y, t), mix(a.at.z, b.at.z, t)),
)

private fun smooth(from: Float, to: Float, x: Float) = ((x - from) / (to - from)).coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

/**
 * The glove as a model that a finger can turn. A part that is [chosen] is taken out, turned to its best side and brought
 * close; [notes] are written around it, each with a line to the part it is about.
 */
@Composable
fun GloveViewer(
    model: GloveModel, chosen: Part?, onChoose: (Part?) -> Unit, notes: List<Note>, broken: Set<Part>, running: Set<Motor>, alive: Boolean, description: String,
    onFailed: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit,
) {
    val stage = remember(model) { Stage(model) }
    LaunchedEffect(stage, chosen) { stage.show(chosen) }
    val colors = modelColors(alive)
    val density = LocalDensity.current.density
    val now by rememberUpdatedState(chosen)
    val choose by rememberUpdatedState(onChoose)
    Box(
        modifier
            .draggable(
                rememberDraggableState { stage.turn(it / density * DEGREES_PER_DP) }, Orientation.Horizontal,
                onDragStopped = { v ->
                    var before = 0f
                    AnimationState(0f, v / density * DEGREES_PER_DP).animateDecay(exponentialDecay(frictionMultiplier = 2.4f)) { stage.turn(value - before); before = value }
                },
            )
            .pointerInput(stage) {
                detectTapGestures { at ->
                    val open = now
                    if (open == null) choose(stage.partAt(at, size.width.toFloat(), size.height.toFloat(), SLACK.toPx()))
                    else if (stage.boxes(open, size.width.toFloat(), size.height.toFloat()).none { it.inflate(SLACK.toPx() / 2).contains(at) }) choose(null)
                }
            },
    ) {
        val busy = running.mapTo(HashSet()) { it.pieces.first() }
        ModelView(model, { stage.scene(colors, density, broken, busy) }, onFailed, Modifier.fillMaxSize().semantics { contentDescription = description })
        if (chosen == Part.MOTORS) MotorWaves(model, running, stage::camera, stage::open, Modifier.matchParentSize())
        Notes(notes, stage, Modifier.matchParentSize())
        content()
    }
}

/** A finger covers about this much more than the point it touches. */
private val SLACK = 24.dp
private const val DEGREES_PER_DP = 0.45f

// ---------------------------------------------------------------- What is written around a part

/** A [value] and below it what it is, at [place] in the view, with a line to these [pieces] of the model. */
data class Note(val value: String, val label: String, val pieces: Collection<String>, val place: Alignment, val bad: Boolean = false)

@Composable
private fun Notes(notes: List<Note>, stage: Stage, modifier: Modifier) {
    val measurer = rememberTextMeasurer()
    val c = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val bad = AppTheme.extended.critical
    Box(
        modifier.semantics { contentDescription = notes.joinToString { "${it.label} ${it.value}" } }.drawWithCache {
            val laid = notes.map { n ->
                val right = n.place == Alignment.TopEnd || n.place == Alignment.BottomEnd
                val width = Constraints(maxWidth = (size.width * if (n.place == Alignment.TopStart) 0.62f else 0.42f).toInt())
                fun text(s: String, style: TextStyle, color: Color) = measurer.measure(s, style.copy(color = color, textAlign = if (right) TextAlign.End else TextAlign.Start), constraints = width)
                Laid(n, text(n.value, type.titleLarge, if (n.bad) bad.text else c.onSurface), text(n.label, type.bodySmall, c.onSurfaceVariant), right)
            }
            onDrawBehind {
                val taken = ArrayList<Offset>()
                for (l in laid) note(l, stage, taken, if (l.note.bad) bad.line else c.onSurface, c.surfaceContainerLowest)
            }
        },
    )
}

private class Laid(val note: Note, val value: TextLayoutResult, val label: TextLayoutResult, val right: Boolean)

/** The number stands on a line that goes on to the part and ends there in a ring. No two lines end in one of the places [taken]. */
private fun DrawScope.note(l: Laid, stage: Stage, taken: MutableList<Offset>, ink: Color, ground: Color) {
    val alpha = stage.arrived
    if (alpha == 0f) return
    val edge = 18.dp.toPx()
    val gap = 4.dp.toPx()
    val pen = 1.8.dp.toPx()
    val width = max(l.value.size.width, l.label.size.width).toFloat()
    val height = l.value.size.height + 2 * gap + l.label.size.height
    val top = when (l.note.place) { Alignment.TopStart -> 14.dp.toPx(); Alignment.TopEnd -> 56.dp.toPx(); else -> size.height - 14.dp.toPx() - height }
    val left = if (l.right) size.width - edge - width else edge
    // The line leaves the shelf on the side of the part: below the words for what stands at the top left, or it would cross them.
    val over = l.note.place == Alignment.TopStart
    val shelf = if (over) top + height + gap else top + l.value.size.height + gap
    val corner = Offset(if (l.right) left else left + width, shelf)
    val apart = 26.dp.toPx()
    val spots = stage.spots(l.note.pieces, size.width, size.height).ifEmpty { return }
    val at = (spots.filter { s -> taken.none { (it - s).getDistance() < apart } }.ifEmpty { spots }).minBy { (it - corner).getDistanceSquared() }
    taken += at
    val end = if (over) Offset((at.x + (at.y - shelf) * 0.4f).coerceIn(left, corner.x), shelf) else corner
    // What is behind the words would only disturb them.
    drawRoundRect(ground, Offset(left, top) - Offset(gap, gap), Size(width + 2 * gap, height + 2 * gap), CornerRadius(2 * gap), alpha = 0.8f * alpha)
    val ring = 3.6.dp.toPx()
    val stop = at + (end - at).let { it / max(it.getDistance(), 1f) } * ring
    drawLine(ink, Offset(left, shelf), Offset(left + width, shelf), pen, StrokeCap.Round, alpha = alpha)
    drawLine(ink, end, stop, pen, StrokeCap.Round, alpha = alpha)
    drawCircle(ground, ring, at, alpha = alpha)
    drawCircle(ink, ring, at, alpha = alpha, style = Stroke(pen))
    fun x(t: TextLayoutResult) = if (l.right) left + width - t.size.width else left
    drawText(l.value, topLeft = Offset(x(l.value), top), alpha = alpha)
    drawText(l.label, topLeft = Offset(x(l.label).roundToInt().toFloat(), top + l.value.size.height + 2 * gap), alpha = alpha)
}
