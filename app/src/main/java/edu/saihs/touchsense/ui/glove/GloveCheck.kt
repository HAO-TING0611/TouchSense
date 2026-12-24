package edu.saihs.touchsense.ui.glove

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Motor
import edu.saihs.touchsense.ui.components.GloveDrawing
import edu.saihs.touchsense.ui.components.PartLook
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.Round
import kotlin.math.max
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** Something the glove checks. Its [pieces] go back into place after it. [part]: what gets the mark; null: nothing does. */
class CheckStep(val part: Part?, val pieces: List<String>)

/**
 * The hardware check on the model. The glove comes apart; each part lights up while it is checked, goes back and gets a
 * mark. What is broken stays outside, in red. When everything is [healthy], the glove turns round once, faster and
 * faster, and is done. [run] counts the checks that were started; [look] tells how a step went, UNKNOWN before that.
 * [tried]: a motor that runs now. [onPlaying]: whether the picture still moves; it ends later than the check.
 */
@Composable
fun GloveCheck(
    steps: List<CheckStep>, look: (CheckStep) -> PartLook, run: Int, running: Boolean, healthy: Boolean, tried: Motor?, onPlaying: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = rememberGloveModel()
    var failed by remember { mutableStateOf(false) }
    val model = loaded?.getOrNull()?.takeIf { !failed }
    Box(modifier.fillMaxWidth().height(CHECK_HEIGHT), Alignment.Center) {
        if (model != null) {
            val assembly = remember(steps) { Assembly(steps) }
            val looks by rememberUpdatedState(look)
            val busy by rememberUpdatedState(running)
            val good by rememberUpdatedState(healthy)
            LaunchedEffect(assembly, run) {
                if (!busy) return@LaunchedEffect assembly.finish({ looks(it) }, good)
                onPlaying(true)
                try { assembly.play({ looks(it) }, { busy }, { good }) } finally { onPlaying(false) }
            }
            // The motors are under the case; they show while one of them is tried.
            val motors by animateFloatAsState(if (tried != null) 1f else 0f, tween(300))
            val colors = modelColors()
            val density = LocalDensity.current.density
            ModelView(model, { assembly.scene(colors, density, motors, tried) }, { failed = true }, Modifier.fillMaxSize())
            MotorWaves(model, setOfNotNull(tried), { ModelCamera(assembly.look, it.width, it.height) }, { assembly.case.value }, Modifier.fillMaxSize())
            Marks(model, assembly)
            Done(assembly, Modifier.align(Alignment.TopStart))
        } else if (loaded != null) GloveDrawing({ part -> steps.firstOrNull { it.part == part }?.let(look) ?: PartLook.UNKNOWN }, battery = null, Motor.ALL)
    }
}

/** How far the glove is on its way apart and together again. */
@Stable
private class Assembly(val steps: List<CheckStep>) {
    /** What no step moves, above all the case: 0 closed, 1 open. */
    val case = Animatable(0f)
    /** For each step: how far out it is, how much it stands out, and the size of its mark. */
    val out = List(steps.size) { Animatable(0f) }
    val lit = List(steps.size) { Animatable(0f) }
    val marks = List(steps.size) { Animatable(0f) }
    /** 0: near the closed glove, 1: a step back. */
    private val view = Animatable(0f)
    private val turn = Animatable(0f)
    val done = Animatable(0f)
    var broken by mutableStateOf(emptySet<Part>())
        private set

    suspend fun play(look: (CheckStep) -> PartLook, running: () -> Boolean, healthy: () -> Boolean) = coroutineScope {
        broken = emptySet()
        for (a in lit + marks + turn + done) a.snapTo(0f)
        (out + case + view).map { launch { it.animateTo(1f, tween(1_100, easing = EaseInOutCubic)) } }.joinAll()
        val moves = steps.mapIndexed { i, step ->
            // While the glove still checks it, it is half lit.
            launch { lit[i].animateTo(0.5f, tween(250)) }
            val known = snapshotFlow { look(step).takeIf { it != PartLook.UNKNOWN || !running() } }.filterNotNull().first()
            if (known == PartLook.BROKEN && step.part != null) broken += step.part
            val move = launch {
                lit[i].animateTo(if (known == PartLook.UNKNOWN) 0f else 1f, tween(200))
                if (step.part !in broken) out[i].animateTo(0f, tween(550, easing = EaseInOutCubic))
                if (known != PartLook.UNKNOWN) marks[i].animateTo(1f, POP)
            }
            delay(450)
            move
        }
        moves.joinAll()
        snapshotFlow { running() }.first { !it }
        listOf(launch { case.animateTo(0f, tween(900, easing = EaseInOutCubic)) }, launch { view.animateTo(rest, tween(900, easing = EaseInOutCubic)) }).joinAll()
        if (healthy()) {
            turn.animateTo(1f, tween(2_800, delayMillis = 200, easing = FASTER))
            done.animateTo(1f, POP)
        }
    }

    /** What [play] ends with, at once. */
    suspend fun finish(look: (CheckStep) -> PartLook, healthy: Boolean) {
        broken = steps.filter { look(it) == PartLook.BROKEN }.mapNotNullTo(HashSet()) { it.part }
        steps.forEachIndexed { i, step ->
            val known = if (look(step) == PartLook.UNKNOWN) 0f else 1f
            out[i].snapTo(if (step.part in broken) 1f else 0f)
            lit[i].snapTo(known)
            marks[i].snapTo(known)
        }
        case.snapTo(0f)
        view.snapTo(rest)
        turn.snapTo(0f)
        done.snapTo(if (healthy) 1f else 0f)
    }

    /** What is broken lies beside the glove and has to be in the picture, too. */
    private val rest get() = if (broken.isEmpty()) 0f else 0.35f

    val look: Look get() = mix(GLOVE_CLOSED, GLOVE_APART, view.value).let { it.copy(yaw = it.yaw + 360 * turn.value) }

    /** The marks would swim over the glove while it turns. */
    val still: Float get() = if (turn.value == 0f) 1f else max(1 - turn.value * 12, (turn.value - 0.96f) / 0.04f).coerceIn(0f, 1f)

    /** How far out [piece] is: the lid of a broken battery closes, though the battery stays outside. */
    fun openOf(piece: String): Float {
        val i = steps.indexOfFirst { piece in it.pieces }
        if (i < 0) return case.value
        val part = steps[i].part
        return if (part in broken && piece !in part!!.pieces) case.value else out[i].value
    }

    fun scene(colors: ModelColors, density: Float, motors: Float, tried: Motor?): ModelScene {
        val shown = HashMap<Part, Float>()
        steps.forEachIndexed { i, step ->
            // In the closed glove only what is broken still stands out.
            if (step.part != null) shown[step.part] = lit[i].value * if (step.part in broken) 1f else case.value
        }
        shown[Part.MOTORS] = motors
        return ModelScene(
            look, colors, density, case.value, shown.filterValues { it > 0 }, dim = (view.value * 1.25f).coerceAtMost(0.5f).coerceAtLeast(0.4f * motors), broken,
            tried?.pieces.orEmpty().toSet(), own = steps.flatMap { it.pieces }.associateWith(::openOf),
        )
    }
}

/** A check or a cross on every part that was checked. */
@Composable
private fun Marks(model: GloveModel, assembly: Assembly) {
    val c = MaterialTheme.colorScheme
    val bad = AppTheme.extended.critical.line
    Canvas(Modifier.fillMaxSize()) {
        val camera = ModelCamera(assembly.look, size.width, size.height)
        assembly.steps.forEachIndexed { i, step ->
            val grown = assembly.marks[i].value * assembly.still
            if (step.part != null && grown > 0) mark(camera.middleOf(model.piecesOf(step.part), assembly::openOf), grown, step.part !in assembly.broken, if (step.part in assembly.broken) bad else c.primary, c.surfaceContainerLowest)
        }
    }
}

/** The middle of these pieces on the view. */
fun ModelCamera.middleOf(pieces: List<GloveModel.Piece>, open: (String) -> Float): Offset {
    val boxes = pieces.map { box(it, open(it.id)) }
    return Offset((boxes.minOf { it.left } + boxes.maxOf { it.right }) / 2, (boxes.minOf { it.top } + boxes.maxOf { it.bottom }) / 2)
}

private fun DrawScope.mark(at: Offset, grown: Float, good: Boolean, color: Color, ground: Color) {
    val r = MARK.toPx() / 2 * grown
    drawCircle(ground, r * 1.2f, at)
    drawCircle(color, r, at)
    val lines = if (good) listOf(Offset(-0.42f, 0.02f), Offset(-0.1f, 0.34f), Offset(-0.1f, 0.34f), Offset(0.44f, -0.3f))
    else listOf(Offset(-0.32f, -0.32f), Offset(0.32f, 0.32f), Offset(0.32f, -0.32f), Offset(-0.32f, 0.32f))
    for ((a, b) in lines.chunked(2)) drawLine(ground, at + a * r, at + b * r, 2.dp.toPx() * grown, StrokeCap.Round)
}

/** The last word when nothing is wrong. */
@Composable
private fun Done(assembly: Assembly, modifier: Modifier) {
    if (assembly.done.value == 0f) return
    val c = MaterialTheme.colorScheme
    Row(
        modifier.padding(start = 14.dp, top = 12.dp).background(c.surfaceContainerLowest.copy(alpha = 0.8f), Round.label).padding(horizontal = 6.dp, vertical = 4.dp)
            .graphicsLayer { alpha = assembly.done.value.coerceIn(0f, 1f) }.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.graphicsLayer { scaleX = assembly.done.value; scaleY = scaleX }.size(38.dp).background(c.primary, Round.press), Alignment.Center) { Icon(Signs.check, null, Modifier.size(24.dp), tint = c.onPrimary) }
        Column {
            Text(stringResource(R.string.check_complete), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.check_healthy), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
        }
    }
}

val CHECK_HEIGHT = 244.dp
val MARK = 18.dp
private val POP = spring<Float>(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium)
/** Slow at first, then faster and faster, and a short brake. */
private val FASTER = CubicBezierEasing(0.75f, 0f, 0.85f, 1f)
