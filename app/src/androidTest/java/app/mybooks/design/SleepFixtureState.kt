package app.mybooks.design

import app.mybooks.playback.SleepController
import app.mybooks.playback.SleepState

/** Writes through the production holder so both full and player projections stay consistent. */
internal class SleepFixtureState(private val controller: SleepController) {
    private val holder = SleepController::class.java.getDeclaredField("mutable")
        .apply { isAccessible = true }.get(controller)
    private val setter = holder.javaClass.getDeclaredMethod("setValue", SleepState::class.java)
        .apply { isAccessible = true }
    var value: SleepState
        get() = controller.state.value
        set(value) { setter.invoke(holder, value) }
}
