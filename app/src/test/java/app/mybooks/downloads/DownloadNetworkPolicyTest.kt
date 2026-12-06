package app.mybooks.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadNetworkPolicyTest {
    private class FakeNetwork(var metered: Boolean = false) : NetworkWatcher {
        var change: (() -> Unit)? = null
        var registrations = 0
        override fun isMetered() = metered
        override fun register(onChange: () -> Unit): () -> Unit { registrations++; change = onChange; return { change = null } }
        fun set(value: Boolean) { metered = value; change?.invoke() }
    }

    private fun policy(net: FakeNetwork, stored: String? = null, saved: MutableList<String> = mutableListOf()) =
        DownloadNetworkPolicy({ stored }, { saved += it }, net)

    @Test fun defaultAllowsMeteredNetworks() {
        val p = policy(FakeNetwork(metered = true))
        assertEquals(DownloadNetworkMode.ANY, p.mode.value)
        assertFalse(p.isBlocked())
        assertNull(p.blockReason())
    }

    @Test fun unmeteredOnlyBlocksMeteredButNotOfflineOrUnmetered() {
        val net = FakeNetwork()
        val p = policy(net, stored = "unmetered")
        assertFalse(p.isBlocked())
        net.metered = true
        assertTrue(p.isBlocked())
        assertNotNull(p.blockReason())
    }

    @Test fun modeIsPersistedAndUnknownValuesFallBackToDefault() {
        val saved = mutableListOf<String>()
        val p = policy(FakeNetwork(), saved = saved)
        p.setMode(DownloadNetworkMode.UNMETERED_ONLY)
        assertEquals(listOf("unmetered"), saved)
        assertEquals(DownloadNetworkMode.ANY, policy(FakeNetwork(), stored = "garbage").mode.value)
    }

    @Test fun backupRoundTripsAndTreatsMissingValueAsDefault() {
        val a = policy(FakeNetwork()); a.setMode(DownloadNetworkMode.UNMETERED_ONLY)
        val b = policy(FakeNetwork()); b.importState(a.exportState())
        assertEquals(DownloadNetworkMode.UNMETERED_ONLY, b.mode.value)
        b.importState(null)
        assertEquals(DownloadNetworkMode.ANY, b.mode.value)
    }

    @Test fun listenersHearOnlyBlockedFlipsAndNetworkRegistrationFollowsListeners() {
        val net = FakeNetwork()
        val p = policy(net, stored = "unmetered")
        var calls = 0
        assertEquals(0, net.registrations)
        val remove = p.addListener { calls++ }
        assertEquals(1, net.registrations)
        net.set(false); assertEquals(0, calls)
        net.set(true); assertEquals(1, calls)
        net.set(true); assertEquals(1, calls)
        p.setMode(DownloadNetworkMode.ANY); assertEquals(2, calls)
        remove()
        assertNull(net.change)
    }
}
