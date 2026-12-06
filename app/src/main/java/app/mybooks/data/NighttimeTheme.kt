package app.mybooks.data

import app.mybooks.playback.inSleepWindow

/** The automatic timer and nighttime appearance share the same window, ending at 06:00. */
fun effectiveTheme(settings: ListeningSettings, hour: Int): ThemeMode =
    if (settings.autoSleep && settings.nighttimeBlackTheme && inSleepWindow(hour, settings.sleepHour)) {
        ThemeMode.BLACK
    } else {
        settings.theme
    }
