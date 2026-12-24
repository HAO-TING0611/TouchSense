package edu.saihs.touchsense.ui.nav

import androidx.navigation3.runtime.NavKey
import edu.saihs.touchsense.ui.components.MainTab

/** The tab whose page this is; null for a page that was opened from one of the tabs. */
internal fun tabOf(route: NavKey?): MainTab? = when (route) {
    HomeRoute -> MainTab.HOME
    is AlertsRoute -> MainTab.ALERTS
    DeviceRoute -> MainTab.DEVICE
    else -> null
}

/** The tab that is open, or from which the open page was reached. */
internal val List<NavKey>.tab: MainTab get() = mapNotNull(::tabOf).lastOrNull() ?: MainTab.HOME

/** The root stays: a second quick tap still hits the arrow of the page that is just leaving, and without any page NavDisplay crashes. */
internal fun MutableList<NavKey>.back() {
    if (size > 1) removeAt(lastIndex)
}

/** Home is always the root, so Back from Alerts / Device returns Home. The tab that is open already keeps its filter and its place in the list. */
internal fun MutableList<NavKey>.select(tab: MainTab, pulledUp: Boolean = false) {
    if (tab == tabOf(lastOrNull())) return
    while (size > 1) removeAt(lastIndex)
    when (tab) {
        MainTab.HOME -> Unit
        MainTab.ALERTS -> add(AlertsRoute(pulledUp))
        MainTab.DEVICE -> add(DeviceRoute)
    }
}
