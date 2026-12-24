package edu.saihs.touchsense.ui.nav

import androidx.navigation3.runtime.NavKey
import edu.saihs.touchsense.ui.components.MainTab
import org.junit.Assert.assertEquals
import org.junit.Test

class BackStackTest {
    private fun stack(vararg pages: NavKey) = mutableListOf(*pages)

    @Test
    fun aDoubleTapOnBackLeavesHomeOpen() {
        val s = stack(HomeRoute, AlertDetailRoute(1))
        s.back()
        s.back()
        assertEquals(listOf<NavKey>(HomeRoute), s)
    }

    @Test
    fun theOpenTabIsNotOpenedAgain() {
        // Pulled up from Home. Another page instead of this one would lose the filter and the place in the list.
        val s = stack(HomeRoute, AlertsRoute(pulledUp = true))
        s.select(MainTab.ALERTS)
        assertEquals(listOf(HomeRoute, AlertsRoute(pulledUp = true)), s)
    }

    @Test
    fun everyTabLiesAboveHome() {
        val s = stack(HomeRoute)
        s.select(MainTab.ALERTS)
        s.select(MainTab.DEVICE)
        assertEquals(listOf<NavKey>(HomeRoute, DeviceRoute), s)
        s.select(MainTab.HOME)
        assertEquals(listOf<NavKey>(HomeRoute), s)
    }

    @Test
    fun aPageBelongsToTheTabItWasOpenedFrom() {
        assertEquals(MainTab.ALERTS, stack(HomeRoute, AlertsRoute(), AlertDetailRoute(1)).tab)
        assertEquals(MainTab.DEVICE, stack(HomeRoute, DeviceRoute, AlertLevelsRoute).tab)
        assertEquals(MainTab.HOME, stack(HomeRoute, GloveRoute(details = false)).tab)
    }
}
