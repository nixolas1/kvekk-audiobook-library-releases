package app.mybooks.downloads

import org.libtorrent4j.swig.address
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.ip_filter

/** Fail closed if the bundled native parser cannot represent any configured rule. */
internal fun configuredTorrentIpFilter(): ip_filter {
    fun parsed(raw: String): address {
        val error = error_code()
        val result = address.from_string(raw, error)
        check(!error.failed()) { "Cannot configure the torrent network filter." }
        return result
    }
    return ip_filter().also { filter ->
        for ((first, last) in TorrentNetworkPolicy.blockedRanges) filter.add_rule(parsed(first), parsed(last), 1L)
    }
}
