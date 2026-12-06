package app.mybooks.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.data.LanguagePreferences
import app.mybooks.sources.bookLanguages

@Composable internal fun LanguageSettingsScreen() {
    val context = LocalContext.current
    val preferences = remember(context) { LanguagePreferences.get(context) }
    val filter by preferences.filter.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        Text("Discover, Following, search and series show books in these languages. Your library is never filtered.",
            Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium, color = Muted)
        Row(Modifier.fillMaxWidth().heightIn(min = 41.dp)
            .toggleable(!filter.active, role = Role.Switch, onValueChange = preferences::setAllLanguages)
            .padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("All languages", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Switch(checked = !filter.active, onCheckedChange = null)
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 41.dp)
            .toggleable(filter.includeUnknown, enabled = filter.active, role = Role.Switch, onValueChange = preferences::setIncludeUnknown)
            .padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Books with no listed language", style = MaterialTheme.typography.bodyLarge)
                Text("Many catalogs leave this blank", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            Switch(checked = filter.includeUnknown, onCheckedChange = null, enabled = filter.active)
        }
        HorizontalDivider(Modifier.padding(top = 26.dp, start = 24.dp, end = 24.dp))
        Text("Show books in", Modifier.padding(start = 24.dp, end = 24.dp, top = 26.dp, bottom = 4.dp),
            style = MaterialTheme.typography.labelLarge, color = Muted)
        bookLanguages.forEach { language ->
            val checked = filter.active && language.code in filter.allowed
            Row(Modifier.fillMaxWidth().heightIn(min = 41.dp)
                .toggleable(checked, role = Role.Checkbox, onValueChange = { preferences.setLanguage(language.code, it) })
                .padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Checkbox(checked = checked, onCheckedChange = null)
                Text(language.name, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
