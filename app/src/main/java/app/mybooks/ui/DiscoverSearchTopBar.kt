package app.mybooks.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun DiscoverSearchTopBar(session: ExploreSearchSession) {
    TopAppBar(title = { Text(session.activeQuery, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = { IconButton(onClick = session::clear) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back to Explore") } },
        actions = { IconButton(onClick = session::clear) { Icon(Icons.Rounded.Close, "Clear search") } },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
}
