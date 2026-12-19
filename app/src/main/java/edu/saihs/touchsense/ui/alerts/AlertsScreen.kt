package edu.saihs.touchsense.ui.alerts

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import edu.saihs.touchsense.R
import edu.saihs.touchsense.ble.DeviceRepository
import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.ui.components.AlertSection
import edu.saihs.touchsense.ui.components.SampleData
import edu.saihs.touchsense.ui.components.dayLabel
import edu.saihs.touchsense.ui.components.groupByDay
import edu.saihs.touchsense.ui.components.rememberDateTexts
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.ui.components.AlertRow
import edu.saihs.touchsense.ui.components.CircleIconButton
import edu.saihs.touchsense.ui.components.PageHeader
import edu.saihs.touchsense.ui.components.SectionLabel
import edu.saihs.touchsense.ui.components.severityName
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import edu.saihs.touchsense.ui.theme.TouchSenseTheme
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate

data class AlertsUiState(val sections: List<AlertSection> = emptyList(), val count: Int = 0, val loaded: Boolean = false)

class AlertsViewModel(repo: DeviceRepository) : ViewModel() {
    val state: StateFlow<AlertsUiState> = repo.alerts
        .map { AlertsUiState(groupByDay(it), it.size, loaded = true) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AlertsUiState())
}

/** Full alert history grouped by day, filterable by level; swipe a row left to delete it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlertsScreen(
    state: AlertsUiState,
    onAlertClick: (Alert) -> Unit,
    onDeleteAlert: (Alert) -> Unit,
    onClearAll: () -> Unit,
    contentPadding: PaddingValues = PaddingValues(),
) {
    var filter by rememberSaveable { mutableStateOf<Severity?>(null) }
    val all = remember(state.sections) { state.sections.flatMap { it.alerts } }
    val sections = remember(state.sections, filter) {
        if (filter == null) state.sections
        else state.sections.mapNotNull { sec -> sec.alerts.filter { it.severity == filter }.takeIf { it.isNotEmpty() }?.let { AlertSection(sec.date, it) } }
    }
    val pageBg = MaterialTheme.colorScheme.surfaceContainer
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        var menu by remember { mutableStateOf(false) }
        PageHeader(
            stringResource(R.string.alerts),
            if (state.loaded) pluralStringResource(R.plurals.alerts_count, state.count, state.count) else null,
            Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp),
        ) {
            if (state.count > 0) {
                Box {
                    CircleIconButton(Icons.Rounded.MoreHoriz, stringResource(R.string.cd_more_options), { menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.clear_all)) },
                            leadingIcon = { Icon(Icons.Rounded.DeleteSweep, null) },
                            onClick = { menu = false; onClearAll() },
                        )
                    }
                }
            }
        }
        if (state.loaded && state.sections.isEmpty()) {
            EmptyAlerts(Modifier.fillMaxSize())
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterPill(stringResource(R.string.filter_all, all.size), filter == null) { filter = null }
            for (sev in listOf(Severity.CRITICAL, Severity.WARNING, Severity.CAUTION)) {
                val n = all.count { it.severity == sev }
                if (n > 0) FilterPill(stringResource(R.string.filter_count, stringResource(severityName(sev)), n), filter == sev) { filter = if (filter == sev) null else sev }
            }
        }
        val dateTexts = rememberDateTexts()
        LazyColumn(
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = contentPadding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            sections.forEach { section ->
                stickyHeader(key = "h-${section.date}") {
                    SectionLabel(
                        dayLabel(section.date, LocalDate.now(), dateTexts),
                        Modifier.fillMaxWidth().background(pageBg).padding(vertical = 4.dp),
                    )
                }
                items(section.alerts, key = { it.id }) { alert ->
                    SwipeToDelete(onDelete = { onDeleteAlert(alert) }, modifier = Modifier.animateItem()) {
                        AlertRow(alert, { onAlertClick(alert) })
                    }
                }
            }
        }
    }
}

/** Level filter: filled when chosen, outlined otherwise. */
@Composable
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = if (selected) c.inverseSurface else c.surfaceContainerLowest,
        contentColor = if (selected) c.inverseOnSurface else c.onSurface,
        border = if (selected) null else BorderStroke(1.dp, c.outlineVariant),
        modifier = Modifier.semantics { this.selected = selected },
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
    }
}

/** Swipe end-to-start reveals a delete background and removes the item. */
@Composable
private fun SwipeToDelete(onDelete: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState()
    SwipeToDismissBox(
        state = state,
        modifier = modifier,
        enableDismissFromStartToEnd = false,
        onDismiss = { if (it == SwipeToDismissBoxValue.EndToStart) onDelete() },
        backgroundContent = {
            Box(
                Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(24.dp))
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(end = 24.dp),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Icon(Icons.Rounded.Delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
    ) { content() }
}

/** "No alerts yet" message, shared by Home and the Alerts page. */
@Composable
fun EmptyAlerts(modifier: Modifier = Modifier) {
    Box(modifier.padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Rounded.NotificationsNone, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.no_alerts_yet), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.no_alerts_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Preview(showSystemUi = true)
@Composable
private fun AlertsPreview() = TouchSenseTheme {
    AlertsScreen(AlertsUiState(groupByDay(SampleData.alerts), SampleData.alerts.size, loaded = true), {}, {}, {})
}
