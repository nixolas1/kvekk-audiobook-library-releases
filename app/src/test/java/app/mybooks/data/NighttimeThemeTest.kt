package app.mybooks.data

import org.junit.Assert.assertEquals
import org.junit.Test

class NighttimeThemeTest {
    private val settings = ListeningSettings(autoSleep = true, nighttimeBlackTheme = true, theme = ThemeMode.LIGHT)

    @Test fun switchesOnlyInsideAutomaticWindow() {
        assertEquals(ThemeMode.LIGHT, effectiveTheme(settings, 21))
        assertEquals(ThemeMode.BLACK, effectiveTheme(settings, 22))
        assertEquals(ThemeMode.BLACK, effectiveTheme(settings, 0))
        assertEquals(ThemeMode.BLACK, effectiveTheme(settings, 5))
        assertEquals(ThemeMode.LIGHT, effectiveTheme(settings, 6))
    }

    @Test fun respectsBothOptInsAndPreservesSelectedTheme() {
        assertEquals(ThemeMode.LIGHT, effectiveTheme(settings.copy(autoSleep = false), 23))
        assertEquals(ThemeMode.LIGHT, effectiveTheme(settings.copy(nighttimeBlackTheme = false), 23))
        assertEquals(ThemeMode.SYSTEM, effectiveTheme(settings.copy(theme = ThemeMode.SYSTEM), 12))
        assertEquals(ThemeMode.DARK, effectiveTheme(settings.copy(theme = ThemeMode.DARK), 12))
    }

    @Test fun usesConfiguredStartIncludingAfterMidnight() {
        val early = settings.copy(sleepHour = 1)
        assertEquals(ThemeMode.LIGHT, effectiveTheme(early, 0))
        assertEquals(ThemeMode.BLACK, effectiveTheme(early, 1))
        assertEquals(ThemeMode.LIGHT, effectiveTheme(early, 6))
    }
}
