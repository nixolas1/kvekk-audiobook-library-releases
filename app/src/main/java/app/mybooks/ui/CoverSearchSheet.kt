package app.mybooks.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.mybooks.sources.*
import coil.compose.AsyncImage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CoverSearchSheet(seed: CatalogBook?, search: CoverSearch, saving: Boolean, error: String?,
    onLocal: () -> Unit, onApply: (CoverCandidate) -> Unit, onDismiss: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var result by remember(seed, search, attempt) { mutableStateOf(CoverSearchResult()) }
    var selectedImage by remember(seed, attempt) { mutableStateOf<String?>(null) }
    val selected = result.candidates.firstOrNull { it.image == selectedImage }
    LaunchedEffect(seed, search, attempt) {
        if (seed != null) search.search(seed) { result = it }
    }
    val uriHandler = LocalUriHandler.current
    SheetSystemBars()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !saving })) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.94f).testTag("cover_search")) {
            LazyVerticalGrid(columns = GridCells.Adaptive(132.dp), modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Change cover", style = MaterialTheme.typography.headlineSmall)
                        seed?.let { Text(it.title, style = MaterialTheme.typography.titleMedium) }
                        Text("From your enabled sources and Internet Archive", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = onLocal, enabled = !saving, modifier = Modifier.testTag("cover_local")) { Text("Choose local image") }
                        if (result.searching) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Finding covers" })
                        if (result.unavailable.isNotEmpty()) {
                            Text("Couldn’t reach " + result.unavailable.joinToString(), style = MaterialTheme.typography.bodySmall)
                        }
                        if (!result.searching) Row(verticalAlignment = Alignment.CenterVertically) {
                            val count = result.candidates.size
                            Text(when (count) {
                                0 -> if (result.unavailable.isEmpty()) "No matching covers" else "No covers available"
                                1 -> "1 cover"
                                else -> "$count covers"
                            }, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            TextButton(onClick = { attempt++ }, enabled = !saving) { Text("Search again") }
                        }
                    }
                }
                items(result.candidates, key = { it.image }) { candidate ->
                    key(attempt) {
                        CoverCandidateCard(candidate, selected?.image == candidate.image, !saving,
                            onFailed = { if (selectedImage == candidate.image) selectedImage = null },
                            onSelect = { selectedImage = candidate.image })
                    }
                }
            }
            selected?.let { candidate -> candidate.page?.let { page ->
                TextButton(onClick = { runCatching { uriHandler.openUri(page) } },
                    modifier = Modifier.padding(horizontal = 24.dp)) { Text("View on ${candidate.provider}") }
            } }
            error?.let { Text(it, Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.error) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel") }
                Button(onClick = { selected?.let(onApply) }, enabled = !saving && selected != null,
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("cover_apply")) { Text(if (saving) "Saving…" else "Use cover") }
            }
        }
    }
}

@Composable
private fun CoverCandidateCard(candidate: CoverCandidate, selected: Boolean, enabled: Boolean, onFailed: () -> Unit, onSelect: () -> Unit) {
    var loaded by remember(candidate.image) { mutableStateOf<Boolean?>(null) }
    val colors = MaterialTheme.colorScheme
    Card(onClick = onSelect, enabled = enabled && loaded == true,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant),
        modifier = Modifier.fillMaxWidth().semantics { this.selected = selected }.testTag("cover_candidate")) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AsyncImage(candidate.image, "${candidate.title} cover from ${candidate.provider}",
                Modifier.fillMaxWidth().height(150.dp), contentScale = ContentScale.Fit,
                onSuccess = {
                    loaded = it.result.drawable.intrinsicWidth > 1 && it.result.drawable.intrinsicHeight > 1
                    if (loaded == false) onFailed()
                }, onError = { loaded = false; onFailed() })
            Text(candidate.provider, style = MaterialTheme.typography.labelLarge)
            Text(candidate.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (candidate.author.isNotBlank()) Text(candidate.author, style = MaterialTheme.typography.bodySmall, maxLines = 2,
                overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
            when {
                loaded == false -> Text("Image unavailable", style = MaterialTheme.typography.labelSmall)
                selected -> Text("Selected", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                candidate.exactEdition -> Text("Matching ISBN", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
