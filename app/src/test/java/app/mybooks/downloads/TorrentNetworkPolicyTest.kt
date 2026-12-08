package app.mybooks.downloads

import org.junit.Assert.*
import org.junit.Test

class TorrentNetworkPolicyTest {
    @Test fun rebuildsOnlyApprovedMagnetFields() {
        val hash = "a".repeat(40)
        val result = TorrentNetworkPolicy.sanitizedMagnet("magnet:?xt=urn:btih:$hash&dn=Book&tr=https%3A%2F%2Ftracker.example.com%2Fannounce&tr=http%3A%2F%2F192.168.1.1%2Fannounce&ws=https%3A%2F%2Fseed.example.com&x.pe=10.0.0.1%3A80&dht=localhost&so=1&unknown=value")!!
        assertEquals("magnet:?xt=urn:btih:$hash&dn=Book&tr=https%3A%2F%2Ftracker.example.com%2Fannounce", result)
    }
    @Test fun publicHostTrackerPolicyRejectsLocalAndLiteralDestinations() {
        for (url in listOf("http://127.0.0.1/a", "http://0x7f.0.0.1/a", "http://0177.0.0.1/a", "http://0x7f000001/a", "http://2130706433/a", "udp://10.0.0.1:80", "https://[::1]/a", "https://tracker.local/a", "https://tracker.home./a", "https://name:secret@tracker.example.com/a")) {
            assertNull(url, TorrentNetworkPolicy.trackerUrlOrNull(url))
        }
        assertEquals("udp://tracker.example.com:6969/announce", TorrentNetworkPolicy.trackerUrlOrNull("udp://tracker.example.com:6969/announce"))
    }
}
