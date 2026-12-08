@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.mybooks.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import app.mybooks.sources.CatalogBook
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt

/** One decimal below 10k/10m; whole units above that, with rounding across unit boundaries. */
internal fun compactRatingCount(count: Int): String {
    val n = count.coerceAtLeast(0)
    if (n < 1_000) return n.toString()
    val divisor = if (n >= 999_500) 1_000_000.0 else 1_000.0
    val value = n / divisor
    val rounded = if (value < 10) (value * 10).roundToInt() / 10.0 else value.roundToInt().toDouble()
    val number = if (rounded % 1.0 == 0.0) rounded.toInt().toString() else String.format(Locale.ROOT, "%.1f", rounded)
    return number + if (divisor == 1_000_000.0) "m" else "k"
}

/** Metadata column like Released: muted label, numeric rating with a star and linked count. */
@Composable internal fun GoodreadsRating(rating: Double, count: Int, onOpenRatings: () -> Unit) =
    ProviderRating(rating, count, "Goodreads", onOpenRatings = onOpenRatings)

internal data class BookRating(val rating: Double, val count: Int, val url: String, val provider: String)

internal fun preferredBookRating(book: CatalogBook): BookRating? {
    val audibleRating = book.audibleRating
    val audibleCount = book.audibleRatingCount
    val audibleUrl = app.mybooks.sources.ProviderLinks.rating(book.audibleUrl, "Audible")
    if (book.sourceId in setOf("audible", "audible.owned") && audibleRating != null &&
        audibleCount != null && audibleUrl != null) {
        return BookRating(audibleRating, audibleCount, audibleUrl, "Audible")
    }
    val goodreadsRating = book.goodreadsRating
    val goodreadsCount = book.goodreadsRatingCount
    val goodreadsUrl = app.mybooks.sources.ProviderLinks.rating(book.goodreadsUrl, "Goodreads")
    return if (goodreadsRating != null && goodreadsCount != null && goodreadsUrl != null)
        BookRating(goodreadsRating, goodreadsCount, goodreadsUrl, "Goodreads") else null
}

/** List ratings do not require a count or a provider link to show a known score. */
internal data class InlineRating(val rating: Double, val count: Int?, val url: String?, val provider: String) {
    val displayValue: String get() = String.format(Locale.ROOT, "%.1f", rating)
}

internal fun inlineRating(book: CatalogBook): InlineRating? = when {
    book.audibleRating?.let { it in 0.0..5.0 } == true ->
        InlineRating(book.audibleRating!!, book.audibleRatingCount, app.mybooks.sources.ProviderLinks.rating(book.audibleUrl, "Audible"), "Audible")
    book.goodreadsRating?.let { it in 0.0..5.0 } == true ->
        InlineRating(book.goodreadsRating!!, book.goodreadsRatingCount, app.mybooks.sources.ProviderLinks.rating(book.goodreadsUrl, "Goodreads"), "Goodreads")
    else -> null
}

/** Inline rating text prepared off the UI thread; [InlineBookRating] renders it unchanged. */
internal class InlineRatingDisplay(val rating: InlineRating, val value: String,
    val countLabel: String?, val description: String)

internal fun inlineRatingDisplay(book: CatalogBook): InlineRatingDisplay? = inlineRating(book)?.let { rating ->
    val value = rating.displayValue
    val count = rating.count?.takeIf { it > 0 }
    InlineRatingDisplay(rating, value, count?.let { "(${compactRatingCount(it)})" },
        "$value out of 5 stars on ${rating.provider}" + (count?.let { ", $it ratings" } ?: ""))
}

@Composable internal fun InlineBookRating(book: CatalogBook) {
    inlineRatingDisplay(book)?.let { InlineBookRating(it) }
}

@Composable internal fun InlineBookRating(display: InlineRatingDisplay) {
    val rating = display.rating
    val context = LocalContext.current
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = display.description },
        verticalAlignment = Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(display.value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            Icon(Icons.Rounded.Star, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
        display.countLabel?.let { label ->
            val link = app.mybooks.sources.ProviderLinks.rating(rating.url, rating.provider)
            Text(label, Modifier.padding(start = 4.dp).then(
                if (link != null) Modifier.clickable(role = Role.Button, onClickLabel = "Open ${rating.provider} ratings") {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
                        .onFailure { Toast.makeText(context, "No browser could open ${rating.provider}.", Toast.LENGTH_SHORT).show() }
                } else Modifier), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable private fun ProviderRating(rating: Double, count: Int, provider: String, centered: Boolean = false, onOpenRatings: () -> Unit) {
    val bounded = rating.coerceIn(0.0, 5.0)
    val value = String.format(Locale.ROOT, "%.1f", bounded)
    val color = MaterialTheme.colorScheme.onSurface
    Column(horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start, verticalArrangement = Arrangement.spacedBy(if (centered) 4.dp else 0.dp)) {
        if (centered) Text(provider, color = Muted, style = MaterialTheme.typography.labelMedium)
        else Text(provider, color = Muted, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.semantics { contentDescription = "$value out of 5 stars" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(value, color = color, style = MaterialTheme.typography.bodyMedium)
                Icon(Icons.Rounded.Star, null, Modifier.size(14.dp), tint = color)
            }
            Text("(${compactRatingCount(count)})", Modifier.padding(start = 4.dp)
                .clickable(onClickLabel = "Open $provider ratings", role = Role.Button, onClick = onOpenRatings)
                .semantics { contentDescription = "$count ratings on $provider" },
                color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        }
    }
}

/** Length, release and rating stay centered in one equal-cell row. */
@Composable internal fun BookDetailFacts(facts: List<Pair<String, String?>>, book: CatalogBook) {
    val context = LocalContext.current
    val rating = preferredBookRating(book)
    val cells = mutableListOf<@Composable () -> Unit>()
    facts.forEach { (label, value) ->
        if (value != null) cells.add {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val upcoming = label == "Releases" && releaseIsFuture(book.releaseDate)
                Text(label, color = if (upcoming) MaterialTheme.colorScheme.primary else Muted, style = MaterialTheme.typography.labelMedium)
                if (upcoming) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(Icons.Rounded.Event, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                            Text(value, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium)
                        }
                        releaseCountdown(book.releaseDate)?.let { countdown ->
                            Surface(color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                shape = MaterialTheme.shapes.small) {
                                Text(countdown, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                } else Text(value, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (rating != null) cells.add {
        ProviderRating(rating.rating, rating.count, rating.provider, centered = true) {
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(rating.url))) }
                .onFailure { Toast.makeText(context, "No browser could open ${rating.provider}.", Toast.LENGTH_SHORT).show() }
        }
    }
    DetailMetadataRow(cells)
}
