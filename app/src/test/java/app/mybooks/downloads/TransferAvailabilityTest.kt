package app.mybooks.downloads

import org.junit.Assert.*
import org.junit.Test

class TransferAvailabilityTest {
    @Test fun playRejectsExcludedTransportsEvenWhenMislabeledAsHttp() {
        for (kind in listOf(TransferKind.TORRENT, TransferKind.TORBOX, TransferKind.SOULSEEK)) {
            assertNotNull(TransferAvailability.problem("https://books.example/book.mp3", kind, isPlayDistribution = true))
        }
        for (reference in listOf(
            " MAGNET:?xt=urn:btih:abc ", "soulseek:abc", "torbox:abc",
            "https://books.example/book.TORRENT?download=1",
            "https://books.example/book%2Etorrent#download",
            "https://api.torbox.app/book.mp3", "https://x.tb-cdn.io/book.mp3",
            "https://API.TORBOX.APP./book.mp3", "https://x.tb-cdn.io./book.mp3",
        )) assertNotNull(reference, TransferAvailability.problem(reference, TransferKind.HTTP, isPlayDistribution = true))
    }

    @Test fun playPreservesOrdinaryDirectFilesAndSourceReferences() {
        for (reference in listOf("https://books.example/book.mp3", "https://books.example/download?id=torrent", "https://torbox.app.example/book.mp3")) {
            assertNull(TransferAvailability.problem(reference, TransferKind.HTTP, isPlayDistribution = true))
        }
        assertNull(TransferAvailability.problem("librivox:42", TransferKind.HTTP_SET, isPlayDistribution = true))
        assertNotNull(TransferAvailability.problem("https://books.example/book.mp3", TransferKind.HTTP, "soulseek", true))
    }

    @Test fun playRejectsLibbyPermanentTransfersIncludingMislabeledSources() {
        assertNotNull(TransferAvailability.problem("libby:card:42", TransferKind.LIBBY, isPlayDistribution = true))
        assertNotNull(TransferAvailability.problem("libby:card:42", TransferKind.HTTP, isPlayDistribution = true))
        assertNotNull(TransferAvailability.problem("https://books.example/part.mp3", TransferKind.HTTP, "no.deichman.libby", true))
        assertNull(TransferAvailability.problem("libby:card:42", TransferKind.LIBBY, "no.deichman.libby", false))
    }

    @Test fun directDistributionRetainsAllTransportKinds() {
        TransferKind.entries.forEach { kind ->
            assertNull(TransferAvailability.problem("magnet:?xt=urn:btih:abc", kind, "soulseek", false))
        }
    }
}
