package app.mybooks.sources.audible

/** The old parser appended JSONObject's lowercase null sentinel as a subtitle. */
internal fun audibleDisplayTitle(title: String): String =
    title.removeSuffix(": null").takeIf { it.isNotBlank() } ?: title
