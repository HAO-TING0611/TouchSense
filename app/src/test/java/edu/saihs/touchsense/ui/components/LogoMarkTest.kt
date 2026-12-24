package edu.saihs.touchsense.ui.components

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class LogoMarkTest {
    /** The logo that moves must not differ from the one that Logo/build_logo.py draws. */
    @Test
    fun hasTheLinesOfTheLogo() {
        val logo = File("src/main/res/drawable/logo_mark.xml").readText()
        for (line in (LOGO_HAND.split("M") + LOGO_LID.trimStart('M').trimEnd('Z')).filter { it.isNotEmpty() }) assertTrue(line.take(40), line in logo)
    }
}
