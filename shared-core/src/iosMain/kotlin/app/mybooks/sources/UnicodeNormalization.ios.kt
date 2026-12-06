package app.mybooks.sources

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSString
import platform.Foundation.NSRegularExpression
import platform.Foundation.NSMakeRange
import platform.Foundation.stringByReplacingMatchesInString
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.decomposedStringWithCompatibilityMapping

@OptIn(ExperimentalForeignApi::class)
internal actual fun decomposeUnicode(text: String, compatibility: Boolean): String {
    val value = text as NSString
    return if (compatibility) value.decomposedStringWithCompatibilityMapping else value.decomposedStringWithCanonicalMapping
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun replaceUnicodePattern(text: String, pattern: String, replacement: String): String {
    val regex = NSRegularExpression(pattern = pattern, options = 0u, error = null)
    return regex.stringByReplacingMatchesInString(text, options = 0u,
        range = NSMakeRange(0u, text.length.toULong()), withTemplate = replacement)
}
