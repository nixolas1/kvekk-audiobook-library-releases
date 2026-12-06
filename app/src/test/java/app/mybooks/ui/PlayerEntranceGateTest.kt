package app.mybooks.ui

import org.junit.Assert.*
import org.junit.Test

class PlayerEntranceGateTest {
    @Test fun sameSelectionReopenDoesNotReplayButEveryNewSelectionDoes() {
        val gate = PlayerEntranceGate()
        val first = gate.select("A")
        assertTrue(gate.pending(first))
        gate.consume(first)
        assertFalse(gate.pending(gate.select("A")))
        val second = gate.select("B")
        assertTrue(gate.pending(second))
        gate.consume(second)
        assertTrue(gate.pending(gate.select("A")))
    }
    @Test fun newSessionAndSelectionWhileMinimizedHaveAnEntrance() {
        val gate = PlayerEntranceGate()
        val first = gate.select("A")
        gate.consume(first)
        gate.select("B")
        assertTrue(gate.pending(gate.select("A")))
        val newSession = PlayerEntranceGate()
        assertTrue(newSession.pending(newSession.select("A")))
    }
}
