package app.mybooks.sources.audiobookshelf

import android.net.Uri
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.Fetcher
import coil.fetch.FetchResult
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import okio.buffer
import okio.source
import java.io.File
import java.io.IOException

/** Existing Cover/AsyncImage consumers use a credential-free URI; authentication stays in the native client. */
internal class AudiobookshelfCoverFetcher(private val reference: String, private val repository: AudiobookshelfRepository,
    private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val local = repository.resolveCoverReference(reference) ?: throw IOException("Server artwork is unavailable")
        val file = File(java.net.URI(local))
        return SourceResult(ImageSource(file.source().buffer(), options.context), null, DataSource.DISK)
    }
    class Factory(private val repository: AudiobookshelfRepository) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? =
            if (data.scheme == "abs-cover") AudiobookshelfCoverFetcher(data.toString(), repository, options) else null
    }
    /** Coil must not serve an old remote reference from memory before its account guard is rechecked. */
    class ScopeKeyer(private val repository: AudiobookshelfRepository) : Keyer<Uri> {
        override fun key(data: Uri, options: Options): String? = if (data.scheme == "abs-cover")
            "$data:generation:${repository.connectionGeneration.value}" else null
    }
}
