package edu.saihs.touchsense.ui.alerts

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.DeviceRepository
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.DeviceStatus
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.ui.components.AlertRow
import edu.saihs.touchsense.ui.components.AlertSection
import edu.saihs.touchsense.ui.components.ChoicePill
import edu.saihs.touchsense.ui.components.MARGIN
import edu.saihs.touchsense.ui.components.MainCard
import edu.saihs.touchsense.ui.components.PageName
import edu.saihs.touchsense.ui.components.SampleData
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.TextAction
import edu.saihs.touchsense.ui.components.TopLine
import edu.saihs.touchsense.ui.components.cardPart
import edu.saihs.touchsense.ui.components.dayLabel
import edu.saihs.touchsense.ui.components.groupByDay
import edu.saihs.touchsense.ui.components.rememberDateTexts
import edu.saihs.touchsense.ui.components.rememberToday
import edu.saihs.touchsense.ui.components.severityIcon
import edu.saihs.touchsense.ui.theme.AppTheme
import edu.saihs.touchsense.ui.theme.TouchSenseTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

data class AlertsUiState(val sections: List<AlertSection> = emptyList(), val count: Int = 0, val loaded: Boolean = false, val newest: Long? = null)

class AlertsViewModel(private val repo: DeviceRepository) : ViewModel() {
    val state: StateFlow<AlertsUiState> = repo.history.alerts
        .map { list -> AlertsUiState(groupByDay(list), list.size, loaded = true, newest = list.maxOfOrNull { it.id }) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlertsUiState())

    fun seen(id: Long) = repo.history.setSeen(id)
}

/** Every alert, a card for each day. Pills choose one kind; a row is deleted by swiping it to the left. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlertsScreen(
    state: AlertsUiState,
    status: DeviceStatus?,
    onSeen: (Long) -> Unit,
    onAlertClick: (Alert) -> Unit,
    onDeleteAlert: (Alert) -> Unit,
    onClearAll: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    // On this page all of them are in sight, also those that come in meanwhile.
    LaunchedEffect(state.newest) { state.newest?.let(onSeen) }
    var filter by rememberSaveable { mutableStateOf<Severity?>(null) }
    val all = remember(state.sections) { state.sections.flatMap { it.alerts } }
    // The last one of a kind may have been deleted.
    val kind = filter?.takeIf { f -> all.any { it.severity == f } }
    val sections = remember(state.sections, kind) {
        if (kind == null) state.sections
        else state.sections.mapNotNull { day -> day.alerts.filter { it.severity == kind }.takeIf { it.isNotEmpty() }?.let { AlertSection(day.date, it) } }
    }
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(start = contentPadding.calculateLeftPadding(LayoutDirection.Ltr))) {
        TopLine {
            PageName(stringResource(R.string.alerts), large = true)
            if (state.count > 0) TextAction(stringResource(R.string.clear_all), onClearAll)
        }
        if (all.isEmpty()) {
            if (state.loaded) NoAlerts(status, Modifier.verticalScroll(rememberScrollState()).padding(bottom = contentPadding.calculateBottomPadding()))
            return@Column
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = MARGIN, end = MARGIN, top = 2.dp, bottom = 6.dp), Arrangement.spacedBy(8.dp)) {
            ChoicePill(stringResource(R.string.filter_all, all.size), kind == null, { filter = null })
            for (s in KINDS) if (all.any { it.severity == s }) ChoicePill(stringResource(s.labelRes), kind == s, { filter = s.takeIf { it != kind } })
        }
        val words = rememberDateTexts()
        val today = rememberToday()
        LazyColumn(contentPadding = PaddingValues(start = MARGIN, end = MARGIN, bottom = contentPadding.calculateBottomPadding())) {
            sections.forEach { day ->
                stickyHeader(key = "day ${day.date}") {
                    Text(
                        dayLabel(day.date, today, words),
                        Modifier.fillMaxWidth().background(c.surface).padding(start = 10.dp, top = 12.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
                    )
                }
                itemsIndexed(day.alerts, key = { _, it -> it.id }) { i, alert ->
                    SwipeToDelete({ onDeleteAlert(alert) }, Modifier.animateItem().cardPart(i == 0, i == day.alerts.lastIndex, c.outlineVariant)) {
                        AlertRow(alert, words, today, { onAlertClick(alert) }, dayKnown = true)
                    }
                }
            }
        }
    }
}

/** The worst first. */
private val KINDS = listOf(Severity.CRITICAL, Severity.WARNING, Severity.CAUTION, Severity.COLD, Severity.SHARP)

@Composable
private fun SwipeToDelete(onDelete: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    val threshold = SwipeToDismissBoxDefaults.positionalThreshold
    SwipeToDismissBox(
        // Not rememberSwipeToDismissBoxState: the list keeps that for a row that has left it, so an alert that Undo brings back would be deleted again.
        state = remember { SwipeToDismissBoxState(SwipeToDismissBoxValue.Settled, threshold) },
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        onDismiss = { if (it == SwipeToDismissBoxValue.EndToStart) onDelete() },
        backgroundContent = {
            Box(Modifier.fillMaxSize().background(c.surfaceContainer).padding(end = 22.dp), Alignment.CenterEnd) { Icon(Signs.delete, stringResource(R.string.delete), Modifier.size(22.dp)) }
        },
    ) { content() }
}

/** Before the first alert: everything the glove will list here, with its sign and from where on it warns. */
@Composable
private fun NoAlerts(status: DeviceStatus?, modifier: Modifier = Modifier) = Column(modifier) {
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    MainCard {
        Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 20.dp, bottom = 14.dp)) {
            Text(stringResource(R.string.no_alerts_yet), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.no_alerts_kinds), Modifier.padding(top = 2.dp, bottom = 10.dp), style = MaterialTheme.typography.bodyMedium, color = faint)
            for (kind in KINDS) Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Icon(severityIcon(kind), null, Modifier.size(24.dp), tint = AppTheme.extended.severity(kind).text)
                Text(stringResource(kind.labelRes), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (status != null) Text(from(kind, status), style = MaterialTheme.typography.bodyMedium, color = faint)
            }
        }
    }
}

/** Where the glove begins to warn of [kind]. */
@Composable
private fun from(kind: Severity, s: DeviceStatus): String = when (kind) {
    Severity.CAUTION -> stringResource(R.string.from_c, s.triggerC.roundToInt())
    Severity.WARNING -> stringResource(R.string.from_c, s.warningC.roundToInt())
    Severity.CRITICAL -> stringResource(R.string.from_c, s.criticalC.roundToInt())
    Severity.COLD -> stringResource(R.string.below_c, s.coldC.roundToInt())
    Severity.SHARP -> stringResource(R.string.when_close)
}

@Preview(showSystemUi = true)
@Composable
private fun AlertsPreview() = TouchSenseTheme {
    AlertsScreen(AlertsUiState(groupByDay(SampleData.alerts), SampleData.alerts.size, loaded = true), SampleData.status, {}, {}, {}, {})
}

@Preview(showSystemUi = true)
@Composable
private fun NoAlertsPreview() = TouchSenseTheme { AlertsScreen(AlertsUiState(loaded = true), SampleData.status, {}, {}, {}, {}) }
