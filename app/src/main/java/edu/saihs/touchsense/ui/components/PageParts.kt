package edu.saihs.touchsense.ui.components

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.ConnectionState
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.Round

/** The empty edge beside the cards. */
val MARGIN = 12.dp

/** Between two cards. */
val SPACE = 10.dp

/** Whether the phone lies on its side: then a page has two columns, and the bar with the tabs floats at the left. */
@Composable
fun isWide(): Boolean = LocalConfiguration.current.let { it.screenWidthDp >= 600 && it.screenWidthDp > it.screenHeightDp }

// ---------------------------------------------------------------- Pages

/**
 * A page under its [top] line: first [main], the one card that matters most, then [more]. The top line stays in place.
 * [pull]: a swipe up at the end of [more] leads on to another page.
 */
@Composable
fun CardPage(contentPadding: PaddingValues, top: @Composable () -> Unit, main: @Composable ColumnScope.() -> Unit, more: @Composable ColumnScope.() -> Unit, pull: PullUp? = null) {
    val bottom = contentPadding.calculateBottomPadding()
    @Composable
    fun part(modifier: Modifier, pull: PullUp?, vararg content: @Composable ColumnScope.() -> Unit) = Box(if (pull == null) modifier else modifier.nestedScroll(pull)) {
        val scroll = pull?.scroll ?: rememberScrollState()
        val ground = MaterialTheme.colorScheme.surface
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).then(if (pull == null) Modifier else Modifier.graphicsLayer { translationY = -pull.lift }).padding(bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(SPACE),
        ) { content.forEach { it() } }
        // What scrolls away under the top line fades out instead of being cut off.
        Spacer(
            Modifier.fillMaxWidth().height(18.dp).graphicsLayer { alpha = (scroll.value / 18.dp.toPx()).coerceAtMost(1f) }
                .background(Brush.verticalGradient(listOf(ground, ground.copy(alpha = 0f)))),
        )
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(start = contentPadding.calculateLeftPadding(LayoutDirection.Ltr))) {
        top()
        if (isWide()) Row(Modifier.weight(1f)) {
            part(Modifier.weight(1f).fillMaxHeight(), null, main)
            part(Modifier.weight(1f).fillMaxHeight(), pull, more)
        } else part(Modifier.weight(1f).fillMaxWidth(), pull, main, more)
    }
}

/** One slim line at the top of every page. */
@Composable
fun TopLine(modifier: Modifier = Modifier, start: Dp = 22.dp, content: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = start, end = 10.dp), verticalAlignment = Alignment.CenterVertically, content = content)

/** The name of a page in its top line; [large] for the tabs. */
@Composable
fun RowScope.PageName(title: String, large: Boolean = false) = Text(
    title, Modifier.weight(1f).semantics { heading() }, style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall,
    maxLines = 1, overflow = TextOverflow.Ellipsis,
)

/** The app's logo and name in the top line. With a [link] to a glove the logo shows how that is. */
@Composable
fun AppName(modifier: Modifier = Modifier, link: ConnectionState? = null) {
    val name = stringResource(R.string.app_name)
    Row(modifier.clearAndSetSemantics { contentDescription = name }, Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
        if (link == null) Icon(painterResource(R.drawable.logo_mark), null, Modifier.height(33.dp)) else LogoMark(link, Modifier.height(33.dp))
        Icon(painterResource(R.drawable.wordmark), null, Modifier.wholeOrNot().height(dimensionResource(R.dimen.wordmark)))
    }
}

/** Left out where there is no room for all of it: half a word is worse than none. */
private fun Modifier.wholeOrNot() = layout { measurable, constraints ->
    val p = measurable.measure(Constraints())
    if (p.width > constraints.maxWidth) layout(0, 0) {} else layout(p.width, p.height) { p.place(0, 0) }
}

/** The top line of a page that was opened from another one. */
@Composable
fun BackLine(title: String, onBack: () -> Unit, action: @Composable RowScope.() -> Unit = {}) = TopLine(start = 6.dp) {
    PlainIconButton(Signs.back, stringResource(R.string.cd_back), onBack)
    PageName(title)
    action()
}

/** A sign that can be pressed, without a button's shape. */
@Composable
fun PlainIconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) = Box(
    modifier.size(48.dp).clip(Round.press).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = description },
    contentAlignment = Alignment.Center,
) { Icon(icon, null, Modifier.size(24.dp)) }

/** A word that can be pressed, at the end of a line. */
@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) = Box(
    modifier.clip(Round.press).clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
) { Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }

/** What the card below is about. */
@Composable
fun SectionHead(title: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) =
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 22.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        action()
    }

@Composable
fun Gap(h: Dp) = Spacer(Modifier.height(h))

// ---------------------------------------------------------------- Cards

/** The one card of a page that matters most. It takes the [color] of a danger while the glove warns. */
@Composable
fun MainCard(
    modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.surfaceContainerLowest, contentColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable ColumnScope.() -> Unit,
) {
    val ground by animateColorAsState(color, label = "card")
    Surface(modifier.fillMaxWidth().padding(horizontal = MARGIN), Round.main, ground, contentColor) { Column(content = content) }
}

/** A smaller card made of [InfoRow]s that belong together, with a thin line between them. */
@Composable
fun InfoCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val card = MaterialTheme.colorScheme.surfaceContainerLowest
    val line = MaterialTheme.colorScheme.outlineVariant
    Column(
        modifier.fillMaxWidth().padding(horizontal = MARGIN).clip(Round.info).drawBehind {
            // The rows cover it; it is seen only between them.
            drawRect(card)
            drawRect(line, Offset(16.dp.toPx(), 0f), Size(size.width - 32.dp.toPx(), size.height))
        },
        verticalArrangement = Arrangement.spacedBy(1.dp), content = content,
    )
}

@Composable
fun InfoRow(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) = Row(
    modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLowest)
        .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick))
        .heightIn(min = 54.dp).padding(horizontal = 16.dp, vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), content = content,
)

/** For a row that moves on its own in a long list, but looks like a part of an [InfoCard]. */
fun Modifier.cardPart(first: Boolean, last: Boolean, line: Color): Modifier {
    val top = if (first) 16.dp else 0.dp
    val bottom = if (last) 16.dp else 0.dp
    return clip(RoundedCornerShape(top, top, bottom, bottom)).drawWithContent {
        drawContent()
        if (!first) drawRect(line, Offset(16.dp.toPx(), 0f), Size(size.width - 32.dp.toPx(), 1.dp.toPx()))
    }
}

/** A setting and what it is set to; press it to change that. */
@Composable
fun SettingRow(icon: ImageVector, title: String, value: String?, onClick: () -> Unit) = InfoRow(onClick = onClick) {
    Icon(icon, null, Modifier.size(22.dp))
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
    if (value != null) {
        Text(
            value, Modifier.widthIn(max = 170.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
        )
    }
    Icon(Signs.forward, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What a row is about, and in small what there is to say about it. */
@Composable
fun RowScope.TitleAndText(title: String, text: String?, modifier: Modifier = Modifier) = Column(modifier.weight(1f)) {
    Text(title, style = MaterialTheme.typography.titleSmall)
    if (text != null) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Something that is on or off; the whole row can be pressed. */
@Composable
fun SwitchRow(title: String, text: String?, on: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) =
    InfoRow(Modifier.toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange)) {
        TitleAndText(title, text)
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }

/** Something to know, with a drawing of it at the left. */
@Composable
fun NoteRow(title: String, text: String?, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier, sign: @Composable () -> Unit) = InfoRow(modifier, onClick) {
    sign()
    TitleAndText(title, text, Modifier.padding(vertical = 2.dp))
    if (onClick != null) Icon(Signs.forward, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------------------------------------------------------------- What a finger presses

/** The one thing to do now. */
@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    Button(onClick, modifier.heightIn(min = 52.dp), enabled, Round.press, contentPadding = PaddingValues(horizontal = 26.dp)) { Text(text, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }

/** Something else that can be done. */
@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    Button(
        onClick, modifier.heightIn(min = 48.dp), enabled, Round.press, contentPadding = PaddingValues(horizontal = 22.dp),
        colors = ButtonDefaults.buttonColors(c.surfaceContainerHighest, c.onSurface, c.surfaceContainerHighest, c.onSurfaceVariant.copy(alpha = 0.6f)),
    ) { Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center) }
}

/** One of several choices. [bad]: something is wrong with what it stands for. */
@Composable
fun ChoicePill(label: String, chosen: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, bad: Boolean = false, side: Dp = 14.dp) {
    val c = MaterialTheme.colorScheme
    val ground by animateColorAsState(if (chosen) c.primaryContainer else c.surfaceContainerHighest, label = "pill")
    Surface(
        onClick = onClick, shape = Round.press, color = ground, contentColor = if (chosen) c.onPrimaryContainer else c.onSurfaceVariant,
        modifier = modifier.heightIn(min = 38.dp).semantics { selected = chosen },
    ) {
        // The cross takes its room from the sides, so that a row of pills stays a row.
        Row(Modifier.padding(horizontal = if (bad) side - 6.dp else side, vertical = 8.dp), Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            if (bad) Icon(Signs.close, null, Modifier.size(10.dp), tint = AppTheme.extended.critical.text)
            Text(label, style = MaterialTheme.typography.labelMedium, color = if (bad) AppTheme.extended.critical.text else LocalContentColor.current, maxLines = 1)
        }
    }
}

/** Its children side by side, all equally wide; in rows of half as many where they don't fit. */
@Composable
fun EvenRows(modifier: Modifier = Modifier, gap: Dp = 6.dp, content: @Composable () -> Unit) = Layout(content, modifier) { measurables, constraints ->
    val space = gap.roundToPx()
    val widest = measurables.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
    var columns = measurables.size
    while (columns > 1 && columns * widest + (columns - 1) * space > constraints.maxWidth) columns = (columns + 1) / 2
    val width = (constraints.maxWidth - (columns - 1) * space) / columns
    val rows = measurables.map { it.measure(Constraints.fixedWidth(width)) }.chunked(columns)
    layout(constraints.maxWidth, rows.sumOf { row -> row.maxOf { it.height } } + (rows.size - 1) * space) {
        var y = 0
        for (row in rows) {
            row.forEachIndexed { i, it -> it.placeRelative(i * (width + space), y) }
            y += row.maxOf { it.height } + space
        }
    }
}

enum class MainTab(val icon: ImageVector, @param:StringRes val label: Int) {
    HOME(Signs.eyeOpen, R.string.nav_home), ALERTS(Signs.bell, R.string.alerts), DEVICE(Signs.hand, R.string.nav_device)
}

/** The height of the floating bar, or its width at the side of the screen. */
val BAR_SIZE = 60.dp

/**
 * The three main pages, as signs only: each page says at its top which one it is. The bar floats; every page leaves room for it,
 * so that it never covers the end of a card.
 */
@Composable
fun FloatingBar(selected: MainTab, onSelect: (MainTab) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Surface(modifier, Round.press, c.surfaceContainerHigh, shadowElevation = 6.dp) {
        val tab: @Composable (MainTab, Modifier) -> Unit = { it, size -> Tab(it, it == selected, size) { onSelect(it) } }
        if (isWide()) Column(Modifier.padding(6.dp), Arrangement.spacedBy(4.dp)) { MainTab.entries.forEach { tab(it, Modifier.size(48.dp, 60.dp)) } }
        else Row(Modifier.padding(6.dp), Arrangement.spacedBy(4.dp)) { MainTab.entries.forEach { tab(it, Modifier.size(72.dp, 48.dp)) } }
    }
}

/** Under the floating bar the page fades out, so that nothing looks cut off by it. */
@Composable
fun BarShade(modifier: Modifier = Modifier) {
    val ground = MaterialTheme.colorScheme.surface
    Spacer(modifier.fillMaxWidth().background(Brush.verticalGradient(0f to ground.copy(alpha = 0f), 0.6f to ground.copy(alpha = 0.92f), 1f to ground)))
}

@Composable
private fun Tab(tab: MainTab, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val ground by animateColorAsState(if (on) c.primaryContainer else c.primaryContainer.copy(alpha = 0f), label = "tab")
    Box(modifier.clip(Round.press).background(ground).selectable(on, role = Role.Tab, onClick = onClick), contentAlignment = Alignment.Center) {
        // The name is only read aloud.
        Icon(tab.icon, stringResource(tab.label), Modifier.size(26.dp), tint = if (on) c.onPrimaryContainer else c.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------- Numbers and signs

/** A large number or name that gets smaller when it does not fit, instead of losing its end. */
@Composable
fun BigText(text: String, size: Float, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val line = (size * 1.2f).sp
    // Chinese characters make a higher line than digits: what is below must not move when a name takes the place of a number.
    Box(modifier.heightIn(min = with(LocalDensity.current) { line.toDp() }), contentAlignment = Alignment.CenterStart) {
        Text(
            text, style = MaterialTheme.typography.displayMedium.copy(fontSize = size.sp, lineHeight = line), color = color, maxLines = 1, softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = size.sp, stepSize = 2.sp),
        )
    }
}

private const val NUMBER = 42f

/** The lower part of a main card: two [Number]s side by side. */
@Composable
fun TwoNumbers(modifier: Modifier = Modifier, top: Dp = 10.dp, content: @Composable RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = top, bottom = 16.dp), Arrangement.spacedBy(14.dp), content = content)

/** A number (or a name in its place) and the word that says what it means. */
@Composable
fun RowScope.Number(value: String?, unit: String?, word: String, color: Color = LocalContentColor.current) = Layout(
    {
        Row {
            BigText(value ?: "—", NUMBER, Modifier.weight(1f, fill = false).alignByBaseline(), if (value == null) LocalContentColor.current.copy(alpha = 0.5f) else color)
            if (value != null && unit != null) Text(unit, Modifier.padding(start = 4.dp).alignByBaseline(), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp))
        }
        Text(word, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = LocalContentColor.current.copy(alpha = 0.78f))
    },
    Modifier.weight(1f).alignBy(FirstBaseline).semantics(mergeDescendants = true) {},
) { (big, small), constraints ->
    // Chinese signs are higher and lower than digits. All stand on one line, always equally far below the top: a name in the
    // place of a number moves nothing.
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val a = big.measure(loose)
    val b = small.measure(loose)
    val line = NUMBER.sp.roundToPx()
    val below = line + 11.dp.roundToPx()
    layout(constraints.maxWidth, below + b.height, mapOf(FirstBaseline to line)) {
        a.placeRelative(0, line - (a[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: a.height))
        b.placeRelative(0, below)
    }
}

/** The glove's battery: how full, and a flash while it charges. */
@Composable
fun BatterySign(percent: Int, charging: Boolean, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val level = if (percent < LOW_BATTERY && !charging) AppTheme.extended.warning.line else color
    Canvas(modifier.size(25.dp, 14.dp)) {
        val u = size.width / 25
        drawRoundRect(color, Offset(u, u), Size(20 * u, 12 * u), CornerRadius(3.6f * u), Stroke(1.8f * u))
        drawLine(color, Offset(23.4f * u, 5.4f * u), Offset(23.4f * u, 8.6f * u), 2 * u, StrokeCap.Round)
        if (charging) {
            val pen = 1.8f * u
            drawLine(color, Offset(12.4f * u, 3.2f * u), Offset(8.6f * u, 7.2f * u), pen, StrokeCap.Round)
            drawLine(color, Offset(8.6f * u, 7.2f * u), Offset(13.4f * u, 6.8f * u), pen, StrokeCap.Round)
            drawLine(color, Offset(13.4f * u, 6.8f * u), Offset(9.6f * u, 10.8f * u), pen, StrokeCap.Round)
        } else drawRoundRect(level, Offset(3.4f * u, 3.4f * u), Size(15.2f * u * percent.coerceIn(8, 100) / 100, 7.2f * u), CornerRadius(1.6f * u))
    }
}
