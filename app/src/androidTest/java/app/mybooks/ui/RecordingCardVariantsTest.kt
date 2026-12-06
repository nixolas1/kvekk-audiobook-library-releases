package app.mybooks.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import app.mybooks.data.ThemeMode
import app.mybooks.design.DesignCapture
import app.mybooks.design.DesignComponent
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Review-only native concepts. No live price, account, or production card override. */
class RecordingCardVariantsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Before fun isolated() { assumeTrue(compose.activity.packageName == "app.mybooks.dialqa") }
    @Test fun aCompactCard() = capture(0, "A · Compact card", "recording-variant-a")
    @Test fun bComparisonRows() = capture(1, "B · Comparison rows", "recording-variant-b")
    @Test fun cDisclosureCard() = capture(2, "C · Details on demand", "recording-variant-c")
    private fun capture(variant: Int, title: String, stem: String) {
        compose.setContent { DesignComponent(ThemeMode.DARK) {
            Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("The Lantern Library", style = MaterialTheme.typography.headlineSmall)
                Text("Mira Vale", color = Muted)
                Text("Other audiobook sources", style = MaterialTheme.typography.titleLarge)
                Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Text("Design preview · sample recording and prices", style = MaterialTheme.typography.bodySmall, color = Muted)
                RecordingPrototype(variant, "Libro.fm", "Saskia Maarleveld", "13 h 42 min · M4B", "$24.99", true)
                RecordingPrototype(variant, "Audible", "Saskia Maarleveld", "13 h 42 min · HQ", "$22.50", false)
                RecordingPrototype(variant, "Libby", "Saskia Maarleveld", "13 h 42 min · M4B", "Borrowed", false)
            }
        } }
        DesignCapture.capture(compose, stem, hasText(title), "Test-only comparison concepts with three sample offers; synthetic prices, no live accounts", ThemeMode.DARK, "recording-variants", "component")
    }
}

@Composable private fun RecordingPrototype(variant: Int, provider: String, narrator: String, facts: String, price: String, editions: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    val libby = provider == "Libby"
    val color = MaterialTheme.colorScheme
    @Composable fun Editions() {
        Box {
            TextButton(onClick = { choosing = true }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("2 editions", style = MaterialTheme.typography.labelMedium)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
            }
            DropdownMenu(choosing, { choosing = false }) {
                DropdownMenuItem(text = { Text("Saskia Maarleveld · 2020 · 13 h 42 min") }, onClick = { choosing = false })
                DropdownMenuItem(text = { Text("David Pittu · 2001 · 12 h 18 min") }, onClick = { choosing = false })
            }
        }
    }
    @Composable fun ProviderRow() {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SourceLogo(if (provider == "Libro.fm") "librofm" else if (libby) "no.deichman.libby" else "audible")
            Spacer(Modifier.width(8.dp))
            Text(provider, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            if (editions) Editions()
            IconButton(onClick = {}, Modifier.size(48.dp)) { Icon(Icons.Rounded.MoreVert, "More $provider options") }
        }
    }
    @Composable fun Facts() {
        Text(facts, style = MaterialTheme.typography.bodySmall, color = Muted)
        Text(narrator, style = MaterialTheme.typography.bodyMedium)
    }
    @Composable fun Actions() {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (libby) "In your loans" else price, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = {}) { Text(if (libby) "Manage loan" else "Check library", style = MaterialTheme.typography.labelMedium) }
            FilledTonalButton(onClick = {}) { Text(if (libby) "Download" else "Buy") }
        }
    }
    Surface(shape = RoundedCornerShape(if (variant == 1) 0.dp else 12.dp),
        color = if (variant == 1) color.background else color.surface,
        border = if (variant == 1) null else BorderStroke(1.dp, color.outlineVariant)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = if (variant == 1) 0.dp else 12.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (variant == 0) {
                ProviderRow(); Facts(); Actions()
            } else if (variant == 1) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(provider, fontWeight = FontWeight.SemiBold)
                            if (editions) Editions()
                        }
                        Text(narrator, style = MaterialTheme.typography.bodyMedium)
                        Text(facts, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(price, style = MaterialTheme.typography.titleSmall)
                        FilledTonalButton(onClick = {}) { Text(if (libby) "Download" else "Buy") }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = {}, contentPadding = PaddingValues(0.dp)) { Text(if (libby) "Manage loan" else "Check library") }
                    IconButton(onClick = {}) { Icon(Icons.Rounded.MoreVert, "More $provider options") }
                }
                HorizontalDivider()
            } else {
                ProviderRow()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(narrator, style = MaterialTheme.typography.bodyMedium)
                        Text("13 h 42 min · $price", style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    FilledTonalButton(onClick = {}) { Text(if (libby) "Download" else "Buy") }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { expanded = !expanded }, Modifier.weight(1f), contentPadding = PaddingValues(0.dp)) {
                        Text("Recording details", style = MaterialTheme.typography.labelMedium)
                        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
                    }
                    TextButton(onClick = {}) { Text(if (libby) "Manage loan" else "Check library", style = MaterialTheme.typography.labelMedium) }
                }
                if (expanded) Text("$facts · Released Jan 1, 2020 · English", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}
