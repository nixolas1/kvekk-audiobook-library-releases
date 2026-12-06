package app.mybooks.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.mybooks.DistributionChannel
import app.mybooks.R

/** Bundled provider artwork; the adjacent source name supplies its accessible label. */
@Composable
internal fun SourceLogo(sourceId: String, modifier: Modifier = Modifier) {
    if (sourceId == "librofm") {
        Box(modifier.size(24.dp), contentAlignment = Alignment.Center) {
            Text("L", color = MaterialTheme.colorScheme.onSurface, fontSize = 22.sp, fontWeight = FontWeight.Black)
        }
        return
    }
    if (sourceId == "soulseek") {
        Icon(
            painterResource(R.drawable.source_logo_soulseek),
            contentDescription = null,
            modifier = modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        return
    }
    val artwork = when (sourceId) {
        "audible", "audible.owned" -> R.drawable.source_logo_audible
        "no.deichman.libby" -> R.drawable.source_logo_libby
        "hoopla" -> R.drawable.source_logo_hoopla
        "goodreads" -> R.drawable.source_logo_goodreads
        "org.archive.librivox" -> R.drawable.source_logo_librivox
        "org.openlibrary.metadata" -> R.drawable.source_logo_openlibrary
        "audiobookbay" -> DistributionChannel.audiobookBayLogoRes()
        "kobo" -> R.drawable.source_logo_kobo
        "downpour" -> R.drawable.source_logo_downpour
        else -> null
    }
    val bounds = modifier.size(24.dp)
    if (artwork == null) {
        Icon(Icons.Rounded.Extension, contentDescription = null, modifier = bounds)
    } else {
        val contrast = if (sourceId in setOf("audible", "audible.owned", "kobo", "downpour"))
            Modifier.clip(RoundedCornerShape(5.dp)) else Modifier
        Image(painterResource(artwork), contentDescription = null, modifier = bounds.then(contrast))
    }
}
