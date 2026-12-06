package app.mybooks.downloads

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TorrentPeerHintsTest {
    @get:Rule val temp = TemporaryFolder()
    private val hash = "a".repeat(40)

    @Test fun endpointsSurviveTheHandoffButStayBoundToTheirTorrent() {
        val file = temp.newFile()
        val peers = listOf(TorrentPeerHint("127.0.0.1", 6000), TorrentPeerHint("2001:db8::1", 7000))
        TorrentPeerHints.write(file, hash, peers)
        assertEquals(peers, TorrentPeerHints.read(file, hash))
        assertTrue(TorrentPeerHints.read(file, "b".repeat(40)).isEmpty())
    }

    @Test fun malformedEndpointsAreIgnoredAndTheListIsBounded() {
        val file = temp.newFile()
        val peers = (1..200).map { TorrentPeerHint("127.0.0.1", 6000 + it) } +
            listOf(TorrentPeerHint("https://example.com", 80), TorrentPeerHint("127.0.0.1", -1))
        TorrentPeerHints.write(file, hash, peers)
        assertEquals(TorrentPeerHints.MAX_PEERS, TorrentPeerHints.read(file, hash).size)
        file.writeText("$hash\nnot-a-peer\nexample.com\t80\n127.0.0.1\t999999\n::1\t1234")
        assertEquals(listOf(TorrentPeerHint("::1", 1234)), TorrentPeerHints.read(file, hash))
    }

    @Test fun expiredAndOversizedHintsAreIgnored() {
        val file = temp.newFile()
        TorrentPeerHints.write(file, hash, listOf(TorrentPeerHint("127.0.0.1", 6000)))
        assertTrue(file.setLastModified(System.currentTimeMillis() - 86_401_000))
        assertTrue(TorrentPeerHints.read(file, hash).isEmpty())
        file.writeText("x".repeat(16_385))
        assertTrue(TorrentPeerHints.read(file, hash).isEmpty())
    }
}
