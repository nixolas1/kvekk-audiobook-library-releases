@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.AudiobookApp
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.sources.*
import coil.compose.AsyncImage
import coil.request.ImageRequest
import org.json.JSONObject
import org.junit.*
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * HISTORICAL proposal fixture (2026-11-14): three top-card layouts in a shell mirroring ReleaseAgenda. The user then selected
 * B with revisions, which is now the production featured card (ReleaseCard); the "a" slot therefore renders that production card.
 * The preview-only B and C below are the superseded proposals and are not shipped. Sample titles, dates and artwork.
 */
class ReleaseTopCardVariantsCaptureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var app: AudiobookApp
    private val density get() = app.resources.displayMetrics.density
    private val files = mutableListOf<File>()
    private val ink = Color(0xFFFFF8EF)
    private val amber = Color(0xFFF1B278)

    @Before fun setup() {
        app = compose.activity.application as AudiobookApp
        check(app.packageName == "app.mybooks.redesignqa") { "Fixture requires the isolated QA package." }
        check(compose.activity.resources.configuration.fontScale == 1f)
        compose.runOnUiThread { compose.activity.enableEdgeToEdge() }
    }

    @After fun cleanup() { files.forEach { it.delete() } }

    private fun art(name: String): String {
        val file = File(app.cacheDir, "variant-release-$name").also(files::add)
        InstrumentationRegistry.getInstrumentation().context.assets.open("release-fixtures/$name").use { input -> file.outputStream().use(input::copyTo) }
        return file.toURI().toString()
    }

    private fun entry(id: String, title: String, series: String?, day: LocalDate, cover: String) = ReleaseEntry(
        key = id, workKey = id, region = "US", date = day.toString(), precision = ReleaseDatePrecision.DAY, reason = "Following Sample Author",
        explicitFollow = true, checkedAt = System.currentTimeMillis(),
        book = CatalogBook("audible", id, title, "Sample Author", series = series, releaseDate = day.toString(), coverUrl = cover, sourceUrl = "https://www.audible.com/pd/$id"))

    // ------------------------------------------------------------------ shared pieces for the preview-only variants

    @Composable private fun Backdrop(e: ReleaseEntry, content: @Composable BoxScope.() -> Unit) {
        val context = LocalContext.current
        val request = remember(context, e.book.coverUrl) { ImageRequest.Builder(context).data(e.book.coverUrl).allowHardware(false).size(96).transformations(ReleaseBackdropBlur).build() }
        Card(modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Open details for ${e.book.title}" }, onClick = {}, colors = CardDefaults.cardColors(containerColor = Color(0xFF24232B))) {
            Box(Modifier.fillMaxWidth()) {
                AsyncImage(request, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.3f) }))
                Box(Modifier.matchParentSize().background(Brush.horizontalGradient(0f to Color.Black.copy(alpha = .62f), .45f to Color.Black.copy(alpha = .76f), 1f to Color.Black.copy(alpha = .76f))))
                content()
            }
        }
    }

    @Composable private fun Bell(e: ReleaseEntry, modifier: Modifier) = FilledTonalIconButton(onClick = {}, modifier = modifier.size(48.dp).semantics {
        selected = false; contentDescription = "Remind me about ${e.book.title}" }, colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = ink.copy(alpha = .15f), contentColor = ink)) {
        Icon(Icons.Outlined.NotificationsNone, null, Modifier.size(24.dp))
    }

    @Composable private fun Overflow(e: ReleaseEntry) = IconButton(onClick = {}, modifier = Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreVert, "Options for ${e.book.title}", tint = ink) }

    private fun days(e: ReleaseEntry, today: LocalDate) = java.time.temporal.ChronoUnit.DAYS.between(today, e.day).toInt()
    private fun dateText(e: ReleaseEntry) = e.day!!.format(DateTimeFormatter.ofPattern("d MMMM"))
    private fun byline(e: ReleaseEntry) = listOfNotNull(e.book.series, e.book.author).joinToString(" · ")

    /** B: compact editorial row. Cover left; title, byline and one "N days · date" line integrated at right; bell top-right; footer carries reason and overflow. */
    @Composable private fun VariantB(e: ReleaseEntry, today: LocalDate) = Backdrop(e) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(96.dp).clip(MaterialTheme.shapes.medium)) { Cover(e.book.title, e.book.coverUrl, Modifier.fillMaxSize()) }
                Column(Modifier.weight(1f).padding(end = 56.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(e.book.title, color = ink, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(byline(e), color = ink.copy(alpha = .82f), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.Bottom) {
                        Text(days(e, today).toString(), Modifier.alignByBaseline(), color = ink, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        Text(" days", Modifier.alignByBaseline(), color = ink.copy(alpha = .82f), style = MaterialTheme.typography.labelLarge)
                        Text("  ·  ${dateText(e)}", Modifier.alignByBaseline(), color = amber, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                Text(e.reason, Modifier.weight(1f).padding(bottom = 12.dp), color = ink.copy(alpha = .82f), style = MaterialTheme.typography.bodySmall)
                Overflow(e)
            }
        }
        Bell(e, Modifier.align(Alignment.TopEnd).padding(top = ReleaseBellInset, end = ReleaseBellEndInset))
    }

    /** C: larger cover-led composition. Tall cover, headline title and amber date at right, compact countdown pill in the footer beside reason and overflow. */
    @Composable private fun VariantC(e: ReleaseEntry, today: LocalDate) = Backdrop(e) {
        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.width(120.dp).height(168.dp).clip(MaterialTheme.shapes.medium)) { Cover(e.book.title, e.book.coverUrl, Modifier.fillMaxSize()) }
                Column(Modifier.weight(1f).padding(end = 56.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(e.book.title, color = ink, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(e.day!!.format(DateTimeFormatter.ofPattern("d MMM")), color = amber, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(byline(e), color = ink.copy(alpha = .82f), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.clip(RoundedCornerShape(50)).background(ink.copy(alpha = .15f)).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.Bottom) {
                        Text(days(e, today).toString(), Modifier.alignByBaseline(), color = ink, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(" days to go", Modifier.alignByBaseline(), color = ink.copy(alpha = .9f), style = MaterialTheme.typography.labelLarge)
                    }
                    Text(e.reason, Modifier.padding(bottom = 12.dp), color = ink.copy(alpha = .82f), style = MaterialTheme.typography.bodySmall)
                }
                Overflow(e)
            }
        }
        Bell(e, Modifier.align(Alignment.TopEnd).padding(top = ReleaseBellInset, end = ReleaseBellEndInset))
    }

    /** Native shell mirroring ReleaseAgenda: back header, Upcoming/Released chips, coverage line, then the cards. */
    @Composable private fun Shell(label: String, entries: List<ReleaseEntry>, today: LocalDate, top: @Composable (ReleaseEntry) -> Unit) {
        Scaffold(bottomBar = { NavigationBar { listOf("Library", "Discover", "Profile").forEach { l -> NavigationBarItem(l == "Discover", {}, icon = { Text(l) }) } } }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {}) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Discover") }
                    Text("Releases", style = MaterialTheme.typography.headlineSmall, fontFamily = FontFamily.Serif)
                }
                Row(Modifier.padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(true, {}, { Text("Upcoming") }); FilterChip(false, {}, { Text("Released") }); TextButton(onClick = {}) { Text("Month") }
                }
                LazyColumn(contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text("From your follows and listened series · known dates only.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } }
                    item { top(entries.first()) }
                    item { Text("Later · ${entries[1].day!!.format(DateTimeFormatter.ofPattern("MMMM yyyy"))}", style = MaterialTheme.typography.titleMedium) }
                    items(entries.drop(1).size) { i -> val e = entries[i + 1]; ReleaseCard(e, false, true, false, today, {}, {}, {}) }
                }
            }
        }
    }

    @Test fun threeTopCardVariantsInReleasesScreen() {
        val today = LocalDate.now()
        val wave = art("wave.jpg"); val almond = art("almond.jpg")
        val entries = listOf(
            entry("v1", "A Harbour of Stars", "The Lantern Coast #4", today.plusDays(4), wave),
            entry("v2", "The Glass Orchard", null, today.plusDays(11), almond),
            entry("v3", "The Lantern Coast: A Harbour of Stars Beyond the Last Familiar Shore and Further", "The Lantern Coast #5", today.plusDays(40), wave))
        val variant = mutableStateOf("a")
        val label = { v: String -> "Proposal $v · sample titles, dates and artwork · fixture, not a real agenda" }
        compose.setContent { AppTheme(ThemeMode.DARK) { Surface(Modifier.fillMaxSize()) {
            when (variant.value) {
                "a" -> Shell(label("production"), entries, today) { ReleaseCard(it, true, true, false, today, {}, {}, {}) }
                "b" -> Shell(label("B"), entries, today) { VariantB(it, today) }
                else -> Shell(label("C"), entries, today) { VariantC(it, today) }
            }
        } } }
        val results = JSONObject()
        listOf("a" to "Selected B as shipped (production ReleaseCard)", "b" to "Historical B proposal (preview only, superseded)", "c" to "Historical C proposal (preview only, not selected)").forEach { (key, name) ->
            compose.runOnIdle { variant.value = key }
            val ready = hasContentDescription("Remind me about A Harbour of Stars")
            DesignCapture.awaitDisplayed(compose, ready)
            val card = compose.onNodeWithContentDescription("Open details for A Harbour of Stars").fetchSemanticsNode().boundsInRoot
            val bell = compose.onNodeWithContentDescription("Remind me about A Harbour of Stars").fetchSemanticsNode().boundsInRoot
            val menu = compose.onNodeWithContentDescription("Options for A Harbour of Stars").fetchSemanticsNode().boundsInRoot
            results.put(key, JSONObject().put("cardHeightDp", card.height / density.toDouble()).put("bellTopRightInsetDp", "%.1f,%.1f".format((bell.top - card.top) / density, (card.right - bell.right) / density))
                .put("bellTargetDp", "%.0fx%.0f".format(bell.width / density, bell.height / density)).put("overflowTargetDp", "%.0fx%.0f".format(menu.width / density, menu.height / density))
                .put("overflowBottomInsetDp", (card.bottom - menu.bottom) / density.toDouble()))
            Assert.assertEquals("$key bell top inset", 12f, (bell.top - card.top) / density, 1f)
            Assert.assertEquals("$key bell right inset", 16f, (card.right - bell.right) / density, 1f)
            Assert.assertTrue("$key bell target >= 48dp", bell.width / density >= 47.5f && bell.height / density >= 47.5f)
            Assert.assertTrue("$key overflow target >= 48dp and lower right", menu.width / density >= 47.5f && menu.center.y > card.center.y && menu.center.x > card.center.x)
            Assert.assertTrue("$key bell above overflow", bell.bottom <= menu.top)
            DesignCapture.capture(compose, "releases-top-card-variant-$key", ready,
                "Releases screen in a native shell mirroring ReleaseAgenda (header, chips, coverage line, Later cards). Top card $name. SAMPLE titles/dates/artwork. Only the production slot is shipped; the others are superseded proposals.",
                ThemeMode.DARK, "release-top-card-variants-20261114", "full-screen")
        }
        File(app.getExternalFilesDir(null), "design-captures").apply { mkdirs() }.resolve("release-top-card-variants-measure.json").writeText(results.toString(2))
    }
}
