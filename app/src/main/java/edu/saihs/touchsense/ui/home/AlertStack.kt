package edu.saihs.touchsense.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.ui.components.AlertRow
import edu.saihs.touchsense.ui.components.MARGIN
import edu.saihs.touchsense.ui.components.PullUp
import edu.saihs.touchsense.ui.components.SectionHead
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.TextAction
import edu.saihs.touchsense.ui.components.rememberDateTexts
import edu.saihs.touchsense.ui.components.rememberToday
import edu.saihs.touchsense.ui.theme.Round
import edu.saihs.touchsense.ui.theme.Sight
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The pile gets no higher than this, or it would be crowded. The heading says how many new ones there are. */
private const val LAYERS = 5

/** A tap spreads out at least so many, if there are so many. */
private const val ROWS = 5

/**
 * The newest alerts. Folded they are a pile with as many cards as there are [new] ones, of which the newest can be read;
 * at least one more card lies behind it whenever a tap has something to spread out. After that, [pull]ing the page up opens
 * the page with all [count] of them.
 */
@Composable
fun AlertStack(
    alerts: List<Alert>, new: Int, count: Int, spread: Boolean, onSpread: (Boolean) -> Unit, pull: PullUp,
    onSeen: () -> Unit, onAlertClick: (Alert) -> Unit, onSeeAll: () -> Unit,
) {
    val open = animateFloatAsState(if (spread) 1f else 0f, spring(stiffness = Spring.StiffnessMediumLow), label = "spread")
    val closed by remember { derivedStateOf { open.value == 0f } }
    // Spread out, none is new any more. What the stack was like still counts until it is folded again, so that nothing jumps.
    var stacked by rememberSaveable { mutableIntStateOf(0) }
    val layers = (if (spread) stacked else new).coerceIn(min(2, alerts.size), LAYERS)
    val rows = alerts.take(max(if (closed && !spread) new else stacked, ROWS))
    if (spread) LaunchedEffect(alerts.first().id) { onSeen() }

    val scope = rememberCoroutineScope()
    var start by remember { mutableIntStateOf(0) }
    fun unfold() {
        stacked = new
        onSpread(true)
        // The list opens downwards. Its end comes into view, as long as its beginning stays there.
        scope.launch { withTimeoutOrNull(700) { snapshotFlow { pull.scroll.maxValue }.collectLatest { pull.scroll.animateScrollTo(min(it, start)) } } }
    }
    val folded = alerts.size > 1 && !spread
    val c = MaterialTheme.colorScheme
    val words = rememberDateTexts()
    val today = rememberToday()

    Column(Modifier.onPlaced { start = it.positionInParent().y.roundToInt() }, horizontalAlignment = Alignment.CenterHorizontally) {
        SectionHead(stringResource(R.string.alerts), Modifier.heightIn(min = 48.dp)) {
            HowMany(new, spread) { onSpread(false) }
        }
        val before = remember { alerts.first().id }
        val depths = rows.mapIndexed { i, it -> key(it.id) { depthOf(i, lands = it.id > before) } }
        Layout(
            {
                rows.forEachIndexed { i, alert ->
                    key(alert.id) {
                        val said = when {
                            !folded -> Modifier
                            i == 0 -> Modifier.semantics { expand { unfold(); true } }
                            else -> Modifier.clearAndSetSemantics {}
                        }
                        AlertRow(
                            alert, words, today, { if (folded) unfold() else { onSeen(); onAlertClick(alert) } },
                            said.sheet(i, rows.lastIndex, if (i < layers) layers else 0, c, { min(depths[i].value, layers - 1f) }, { open.value }),
                        )
                    }
                }
            },
            Modifier.padding(horizontal = MARGIN),
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val height = measurables.maxOf { it.maxIntrinsicHeight(width) }
            val sheets = measurables.map { it.measure(Constraints.fixed(width, height)) }
            val tops = sheets.indices.map { i ->
                val depth = depths[i].value
                lerp(drop(min(depth, layers - 1f)).dp.toPx(), max(depth, 0f) * height, open.value).roundToInt()
            }
            layout(width, tops.max() + height) { sheets.forEachIndexed { i, it -> it.place(0, tops[i], -i.toFloat()) } }
        }
        AnimatedVisibility(spread, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) { SeeAll(count, count > rows.size, pull, onSeeAll) }
    }
}

/** Beside the heading: how many are new, or the way to fold the list again. */
@Composable
private fun HowMany(new: Int, spread: Boolean, onFold: () -> Unit) = Box(contentAlignment = Alignment.CenterEnd) {
    if (!spread && new > 0) {
        Text(stringResource(R.string.new_count, new), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    AnimatedVisibility(spread, enter = fadeIn(), exit = fadeOut()) { TextAction(stringResource(R.string.show_less), onFold) }
}

/** Where an alert lies: 0 is in front, 1 behind it, and so on. It moves back when a newer one lands on top; that one comes from above. */
@Composable
private fun depthOf(i: Int, lands: Boolean): State<Float> {
    val depth = remember { Animatable(if (lands) -1f else i.toFloat()) }
    LaunchedEffect(i) { depth.animateTo(i.toFloat(), spring(stiffness = Spring.StiffnessMediumLow)) }
    return depth.asState()
}

/** How much lower the card at this [depth] ends, in dp: 10, 19, 27, 34. The further back, the less can be seen of it. */
private fun drop(depth: Float) = depth * (21 - depth) / 2

/** How much narrower it is at each side, in dp: 12, 23, 33, 42. One that is just landing grows to its full width. */
private fun side(depth: Float) = if (depth < 0) depth * -24 else depth * (25 - depth) / 2

/**
 * One alert: a card of the pile, or a row of the list; [open] tells how far it is from the one to the other. [pile]: how
 * many cards the pile has, 0 when this one is not to be seen in it.
 */
private fun Modifier.sheet(i: Int, last: Int, pile: Int, c: ColorScheme, depth: () -> Float, open: () -> Float): Modifier = graphicsLayer {
    val s = open()
    alpha = if (pile == 0 && s == 0f) 0f else min(1f, 1 + depth())
    shape = Sheet(i, last, depth(), s)
    clip = true
    // The only cards with a shadow and an edge: they lie on each other, all in the same color.
    if (pile > 1) shadowElevation = 3.dp.toPx() * (1 - s)
    spotShadowColor = SHADOW
}.drawWithContent {
    drawContent()
    val s = open()
    val d = depth()
    if (d > 0f && s < 1f) drawRect(lerp(c.surfaceContainerLowest, c.surface, d * 0.12f), alpha = min(d, 1f) * (1 - s))
    if (pile > 1 && s < 1f) {
        val pen = 1.dp.toPx()
        val edge = Sheet(i, last, d, s).edge(size, this, pen / 2)
        // Where nothing lies behind it, a card needs no edge.
        val line = Brush.verticalGradient(0.4f to c.outline.copy(alpha = 0f), 1f to c.outline.copy(alpha = 0.45f))
        drawPath(Path().apply { addRoundRect(edge) }, line, 1 - s, Stroke(pen))
    }
    if (i > 0 && s > 0f) drawRect(c.outlineVariant, Offset(16.dp.toPx(), 0f), Size(size.width - 32.dp.toPx(), 1.dp.toPx()), alpha = s)
}

private val SHADOW = Sight.ground.copy(alpha = 0.7f)

/** In the pile narrower than the row the further back it is, without anything in the row having to move; [open]: only the ends of the list are round. */
private class Sheet(private val i: Int, private val last: Int, private val depth: Float, private val open: Float) : Shape {
    fun edge(size: Size, density: Density, inset: Float = 0f): RoundRect = with(density) {
        val round = 16.dp.toPx() - inset
        val top = CornerRadius(lerp(round, if (i == 0) round else 0f, open))
        val bottom = CornerRadius(lerp(round, if (i == last) round else 0f, open))
        val side = side(depth).dp.toPx() * (1 - open) + inset
        RoundRect(side, inset, size.width - side, size.height - inset, top, top, bottom, bottom)
    }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) = Outline.Rounded(edge(size, density))
}

/** What a swipe up does here; a tap does the same. It fills while the page is pulled, and is full when letting go is enough. */
@Composable
private fun SeeAll(count: Int, more: Boolean, pull: PullUp, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.clip(Round.press).drawBehind { drawRect(c.primaryContainer, alpha = pull.progress) }.clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 18.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(Signs.swipeUp, null, Modifier.size(16.dp), tint = c.primary)
        Text(
            when {
                pull.armed -> stringResource(R.string.release_to_alerts)
                more -> pluralStringResource(R.plurals.see_all_alerts, count, count)
                else -> stringResource(R.string.swipe_to_alerts)
            },
            style = MaterialTheme.typography.labelLarge, color = c.primary,
        )
    }
}
