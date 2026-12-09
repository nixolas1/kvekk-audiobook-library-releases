package app.mybooks.updates

/** A request checks its initiating screen only at readiness, never on a later resume. */
internal class FocusedUpdatePrompt(private var focused: (() -> Boolean)?) {
    private var consumed = false

    fun newRequest() = FocusedUpdatePrompt { focused?.invoke() == true }

    fun dispose() { focused = null }

    fun whenReady(launch: () -> Unit) {
        if (consumed) return
        consumed = true
        val eligible = focused?.invoke() == true
        focused = null
        if (eligible) launch()
    }
}
