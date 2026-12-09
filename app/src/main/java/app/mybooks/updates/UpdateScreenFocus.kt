package app.mybooks.updates

import androidx.compose.runtime.compositionLocalOf

/** Same-window overlays can cover a screen without stopping its activity or composition. */
internal val LocalUpdateScreenUncovered = compositionLocalOf { true }
