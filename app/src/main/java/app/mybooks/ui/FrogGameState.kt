package app.mybooks.ui

import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

internal enum class FrogRun { READY, RUNNING, PAUSED, ENDED }
internal enum class FrogHazard { LOG, MUSHROOM, FLYING, APP_ICON, PLAYER_ICON, LOGO, BOOK, BOOK_COVER, SOURCE_ICON }
internal fun frogScrollSpeed(distance: Float) = .40f + .80f * distance / (distance + 12f)
internal fun frogFlyPoints(speed: Float) = when { speed < .60f -> 1; speed < .80f -> 2; speed < 1f -> 3; else -> 4 }
internal fun frogHazardKind(score: Int, index: Int): FrogHazard {
    val unlocked = FrogHazard.entries.take(when {
        score >= 90 -> 9; score >= 80 -> 8; score >= 65 -> 7; score >= 50 -> 6
        score >= 35 -> 5; score >= 20 -> 4; score >= 10 -> 3; else -> 2
    })
    return unlocked[index % unlocked.size]
}
internal data class FrogObstacle(val x: Float, val width: Float = .085f, val height: Float = .055f, val kind: FrogHazard = FrogHazard.LOG,
    val bottom: Float = 0f, val variant: Int = 0) {
    fun hitsFrog(frogHeight: Float) = x < .24f && x + width > .15f &&
        frogHeight < bottom + height - .012f && frogHeight + .12f > bottom + .012f
}
internal fun frogObstacle(score: Int, index: Int): FrogObstacle {
    val kind = frogHazardKind(score, index)
    val airborne = when (kind) {
        FrogHazard.FLYING, FrogHazard.APP_ICON, FrogHazard.PLAYER_ICON, FrogHazard.LOGO, FrogHazard.SOURCE_ICON -> true
        else -> false
    }
    return FrogObstacle(1.08f, if (kind == FrogHazard.LOG) .085f else .065f,
        if (kind == FrogHazard.LOG) .055f else .07f, kind, if (airborne) .20f else 0f, index)
}
/** Every ground encounter fits one ordinary hop; gaps are visual, never a forced second jump. */
internal fun frogEncounter(score: Int, index: Int, speed: Float): List<FrogObstacle> {
    val obstacle = frogObstacle(score, index)
    if (obstacle.bottom > 0f || score < 25) return listOf(obstacle)
    // Above the tallest ground threshold a short hop provides ~.54 seconds of clearance.
    // Reserve .08 seconds of timing margin and include the frog's .09-wide body overlap.
    val maxWidth = (speed * .46f - .09f).coerceAtLeast(obstacle.width)
    val gap = .02f
    var count = when {
        score >= 100 && index % 5 == 0 -> 3
        score >= 50 && index % 4 == 0 -> 2
        else -> 1
    }
    while (count > 1 && count * .055f + (count - 1) * gap > maxWidth) count--
    if (count > 1) {
        val width = min(.085f, (maxWidth - (count - 1) * gap) / count)
        return List(count) { member -> obstacle.copy(x = obstacle.x + member * (width + gap), width = width) }
    }
    val canWiden = obstacle.kind == FrogHazard.LOG || obstacle.kind == FrogHazard.BOOK || obstacle.kind == FrogHazard.BOOK_COVER
    return listOf(if (canWiden && index % 3 == 0) obstacle.copy(width = min(obstacle.width * 1.6f, maxWidth)) else obstacle)
}
internal data class FrogFly(val x: Float, val height: Float, val caught: Boolean = false, val points: Int = 1)
internal fun frogFlyHeight(fly: FrogFly, elapsed: Float, motion: Boolean) =
    fly.height + if (motion) sin(elapsed * 5f + fly.height * 17f) * .007f else 0f
internal data class FrogCapture(val x: Float, val height: Float, val remaining: Float = .20f)

/** Coordinates are relative to arena width/height; height is measured upward from ground. */
internal class FrogGameState(seed: Int = 7) {
    private val random = Random(seed)
    var status = FrogRun.READY; private set
    var height = 0f; private set
    var velocity = 0f; private set
    var score = 0; private set
    var distance = 0f; private set
    var elapsed = 0f; private set
    var capture: FrogCapture? = null; private set
    var obstacles = listOf<FrogObstacle>(); private set
    var flies = listOf<FrogFly>(); private set
    private var held = false
    private var heldTime = 0f
    private var semanticHold = false
    private var spawnIn = 1.7f
    private var spawned = 0
    // At beginner pace a short hop clears the whole log/body overlap with a useful timing margin.
    internal val scrollSpeed get() = frogScrollSpeed(distance)
    fun start() {
        height = 0f; velocity = 0f; score = 0; distance = 0f; elapsed = 0f; capture = null
        obstacles = emptyList(); flies = emptyList(); held = false; heldTime = 0f; spawnIn = 1.7f
        semanticHold = false; spawned = 0
        status = FrogRun.RUNNING
    }
    fun arenaPress() {
        when (status) {
            FrogRun.READY, FrogRun.ENDED -> start()
            FrogRun.PAUSED -> resume()
            FrogRun.RUNNING -> Unit
        }
        press()
    }
    fun arenaHop(high: Boolean) {
        arenaPress()
        if (high) semanticHold = held else release()
    }
    fun pause() { if (status == FrogRun.RUNNING) status = FrogRun.PAUSED; release() }
    fun resume() { if (status == FrogRun.PAUSED) status = FrogRun.RUNNING }
    fun press() {
        if (status == FrogRun.RUNNING && !held && height <= 0f) {
            velocity = .98f; heldTime = 0f; held = true
        }
    }
    fun release() { held = false; semanticHold = false }
    fun shortHop() { press(); release() }
    fun highHop() { press(); semanticHold = held }
    fun advance(elapsedSeconds: Float, motion: Boolean = true) {
        if (status != FrogRun.RUNNING) return
        var remaining = elapsedSeconds.coerceIn(0f, .05f)
        while (remaining > 0f && status == FrogRun.RUNNING) {
            val dt = min(remaining, 1f / 120f); step(dt, motion); remaining -= dt
        }
    }
    private fun step(dt: Float, motion: Boolean) {
        elapsed += dt
        capture = capture?.let { if (it.remaining > dt) it.copy(remaining = it.remaining - dt) else null }
        val speed = scrollSpeed
        distance += speed * dt
        if (held && heldTime < .22f && velocity > 0) { velocity += 2.1f * dt; heldTime += dt }
        if (semanticHold && heldTime >= .22f) release()
        velocity -= 2.9f * dt
        height = (height + velocity * dt).coerceAtLeast(0f)
        if (height == 0f) velocity = 0f
        obstacles = obstacles.map { it.copy(x = it.x - speed * dt) }.filter { it.x > -.1f }
        flies = flies.map { it.copy(x = it.x - speed * dt) }.filter { it.x > -.1f }
        spawnIn -= dt
        if (spawnIn <= 0f) {
            val variant = spawned++
            val encounter = frogEncounter(score, variant, speed)
            val obstacle = encounter.first()
            val airborne = obstacle.bottom > 0f
            obstacles = obstacles + encounter
            // Ground flies share a single jump arc with their hazard. Air flies reward the safe low lane.
            val flyLead = if (airborne) maxOf(.20f, speed * .55f) else .13f
            flies = flies + FrogFly(1.08f - flyLead,
                if (airborne) .045f else if (random.nextBoolean()) .16f else .27f, points = frogFlyPoints(speed))
            // Even at the fastest pace, allow a held jump to land before the next decision.
            val extraLength = encounter.last().let { it.x + it.width } - (obstacle.x + obstacle.width)
            spawnIn = 1.7f + random.nextFloat() * .6f + extraLength / speed
        }
        val frogLeft = .15f; val frogRight = .24f
        flies = flies.map {
            val flyHeight = frogFlyHeight(it, elapsed, motion)
            if (!it.caught && it.x in (frogLeft - .025f)..(frogRight + .025f) && flyHeight in (height - .02f)..(height + .12f)) {
                capture = FrogCapture(it.x, flyHeight)
                score += it.points; it.copy(caught = true)
            } else it
        }
        if (obstacles.any { it.hitsFrog(height) }) {
            status = FrogRun.ENDED; release()
        }
    }
}
