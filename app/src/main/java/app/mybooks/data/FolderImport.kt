package app.mybooks.data

/** Provider-independent choices used by folder imports. Sidecars never become audio tracks. */
internal fun folderCoverName(names: List<String>, folderName: String, audioNames: List<String>): String? {
    val images = names.filter { it.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png", "webp") }
    fun stem(name: String) = name.substringBeforeLast('.').lowercase()
    return images.sortedWith(compareBy<String> {
        when (stem(it)) {
            "cover" -> 0
            "folder" -> 1
            folderName.lowercase() -> 2
            in audioNames.map(::stem) -> 3
            else -> 4
        }
    }.thenBy(naturalOrder) { it }).firstOrNull { stem(it) in setOf("cover", "folder", folderName.lowercase()) || stem(it) in audioNames.map(::stem) }
        ?: images.singleOrNull()
}

/** External-storage document IDs expose a path; opaque provider IDs do not establish ancestry. */
internal fun folderParentAuthor(authority: String?, documentId: String): String? {
    if (authority != "com.android.externalstorage.documents") return null
    val path = documentId.substringAfter(':', "").trim('/')
    val parts = path.split('/').filter(String::isNotBlank)
    return parts.takeIf { it.size >= 2 }?.get(parts.size - 2)
        ?.takeUnless { it.lowercase() in setOf("audiobooks", "audio books", "books", "download", "downloads", "music", "documents") }
}

data class FolderImportPreview(val book: Book, val folderUri: String)
