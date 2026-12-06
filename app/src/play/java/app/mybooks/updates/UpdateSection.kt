package app.mybooks.updates

import androidx.compose.runtime.Composable

/** Play distribution delivers updates through Google Play rather than an in-app APK downloader. */
@Composable internal fun UpdateSection(open: (String) -> Unit) = Unit

@Composable internal fun ProfileUpdateNotice(enabled: Boolean, open: (String) -> Unit) = Unit
