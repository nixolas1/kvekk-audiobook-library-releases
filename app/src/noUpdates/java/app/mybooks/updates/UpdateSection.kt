package app.mybooks.updates

import androidx.compose.runtime.Composable

/** Store and F-Droid builds deliver updates through their channel rather than an in-app APK downloader. */
@Composable internal fun UpdateSection(open: (String) -> Unit) = Unit

@Composable internal fun ProfileUpdateNotice(enabled: Boolean, open: (String) -> Unit) = Unit
