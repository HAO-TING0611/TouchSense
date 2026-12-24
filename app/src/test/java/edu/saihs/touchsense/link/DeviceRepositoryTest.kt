package edu.saihs.touchsense.link

import edu.saihs.touchsense.link.DeviceRepository.Companion.needsAwake
import edu.saihs.touchsense.link.SavedDevice.Address
import edu.saihs.touchsense.link.SavedDevice.Hotspot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What [DeviceRepository] decides without Android. */
class DeviceRepositoryTest {
    @Test
    fun onlyAddressesThatMakeAUrl() {
        for (host in listOf("touchsense.local", "TouchSense.local", "192.168.43.17", "10.0.2.2", "glove-1")) assertTrue(host, Address(host).valid)
        for (host in listOf("", "192.168..5", "a..b", ".local", "a".repeat(64), "a/b", "host:81", "user@host", "a b", "手套.local")) assertFalse(host, Address(host).valid)
    }

    @Test
    fun onlyHotspotsThatAndroidAccepts() {
        for (password in listOf("", "touchsense", "8 chars!")) assertTrue(password, Hotspot("TouchSense-", password).valid)
        for (password in listOf("seven77", "密碼密碼密碼密碼", "ｔｏｕｃｈｓｅｎｓｅ")) assertFalse(password, Hotspot("TouchSense-", password).valid)
        assertTrue(Hotspot("手套", "").valid)
        assertFalse(Hotspot("", "").valid)
        assertFalse("half an emoji, cut off by the length limit", Hotspot("\uD83E", "").valid)
    }

    private fun awake(offlineMs: Long, linked: Flow<Boolean>, watching: Boolean = true) = runBlocking { needsAwake(flowOf(watching), linked, offlineMs).toList() }

    @Test
    fun thePhoneMaySleepSomeTimeAfterTheLinkIsLost() {
        val gone = flow { emit(true); delay(50); emit(false) }
        assertEquals(listOf(true, false), awake(100, gone))
        assertEquals("nothing is being looked for", listOf(false), awake(100, gone, watching = false))
        assertEquals("a short break", listOf(true), awake(60_000, flow { emit(true); delay(50); emit(false); delay(50); emit(true) }))
        assertEquals("back after a long one", listOf(true, false, true), awake(50, flow { emit(false); delay(500); emit(true) }))
    }
}
