package app.mybooks.data

import android.content.Context
import java.time.LocalDate
import java.time.format.DateTimeParseException

internal enum class FrogGoal { STREAK, MINUTES, BOOKS, LIST, BOOKMARK, SOURCE }

/** Stable keys. Only these one-way awards are persisted, never a second listening log. */
internal enum class FrogReward(val goal: FrogGoal, val target: Int = 1) {
    STREAK_2(FrogGoal.STREAK, 2), STREAK_3(FrogGoal.STREAK, 3), STREAK_7(FrogGoal.STREAK, 7),
    STREAK_14(FrogGoal.STREAK, 14), STREAK_30(FrogGoal.STREAK, 30), STREAK_60(FrogGoal.STREAK, 60),
    MINUTES_5(FrogGoal.MINUTES, 5), MINUTES_30(FrogGoal.MINUTES, 30), HOURS_2(FrogGoal.MINUTES, 120),
    HOURS_10(FrogGoal.MINUTES, 600), HOURS_50(FrogGoal.MINUTES, 3000), HOURS_100(FrogGoal.MINUTES, 6000),
    BOOK_1(FrogGoal.BOOKS), BOOKS_3(FrogGoal.BOOKS, 3), BOOKS_10(FrogGoal.BOOKS, 10),
    FIRST_LIST(FrogGoal.LIST), FIRST_BOOKMARK(FrogGoal.BOOKMARK), ENABLE_SOURCE(FrogGoal.SOURCE),
}

internal data class FrogStreak(val days: Int, val todayMet: Boolean)

internal data class FrogProgress(
    val bestRun: Int = 0, val minutes: Int = 0, val books: Int = 0,
    private val qualified: Set<Long> = emptySet(),
) {
    fun streak(today: LocalDate): FrogStreak {
        val todayMet = today.toEpochDay() in qualified
        var cursor = today.toEpochDay() - if (todayMet) 0L else 1L
        var days = 0
        while (cursor in qualified) {
            days++
            cursor--
        }
        return FrogStreak(days, todayMet)
    }

    fun nextStreak(earned: Set<FrogReward>) = FrogReward.entries.firstOrNull {
        it.goal == FrogGoal.STREAK && it.target > bestRun && it !in earned
    }

    fun amount(reward: FrogReward): Int = when (reward.goal) {
        FrogGoal.STREAK -> bestRun
        FrogGoal.MINUTES -> minutes
        FrogGoal.BOOKS -> books
        else -> 0
    }

    fun unlocked() = FrogReward.entries.filterTo(mutableSetOf()) { amount(it) >= it.target }
}

/** Built from the retained ledger once, then fed only its newly committed slices.
 * A qualifying day is one measured minute on that recorded calendar date. */
internal class FrogListeningTally(activity: ListeningActivityState = ListeningActivityState()) {
    private val partialDays = mutableMapOf<Long, Long>()
    private val runs = mutableMapOf<Long, Int>()
    private var qualifiedSnapshot: Set<Long>? = null
    private val works = mutableSetOf<String>()
    private var totalMs = 0L
    private var longest = 0
    val progress: FrogProgress get() {
        val qualified = qualifiedSnapshot ?: runs.keys.toSet().also { qualifiedSnapshot = it }
        return FrogProgress(longest, (totalMs / MINUTE).toInt(), works.size, qualified)
    }

    init {
        activity.days.forEach { add(it.date, it.durationMs) }
        activity.completions.forEach { finish(it.workKey, it.kind) }
    }

    fun add(date: String, durationMs: Long) {
        if (durationMs <= 0L) return
        // Calendar day numbers also let us inspect neighbors safely at LocalDate.MIN and MAX.
        val day = try { LocalDate.parse(date).toEpochDay() } catch (_: DateTimeParseException) { return }
        totalMs += durationMs.coerceAtMost(Int.MAX_VALUE * MINUTE - totalMs)
        if (day in runs) return
        val accumulated = (partialDays[day] ?: 0L) + durationMs.coerceAtMost(MINUTE)
        if (accumulated < MINUTE) {
            partialDays[day] = accumulated
            return
        }
        partialDays.remove(day)
        // A new day can only touch the ends of existing runs. Join both in O(1),
        // including when a late slice fills a gap between two longer runs.
        val left = runs[day - 1] ?: 0
        val right = runs[day + 1] ?: 0
        val length = left + 1 + right
        runs[day] = length
        runs[day - left] = length
        runs[day + right] = length
        qualifiedSnapshot = null
        longest = maxOf(longest, length)
    }

    fun finish(workKey: String, kind: String) {
        if (kind == "playback" && workKey.isNotBlank()) works.add(workKey)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}

// Only known catalog IDs. Unknown add-ons, peer and consent-gated sources do not count.
private val rewardSources = setOf("audible", "kobo", "librofm", "downpour", "hoopla",
    "no.deichman.libby", "org.archive.librivox", "org.librivox.official",
    "org.openlibrary.metadata", "audiobookdb", "goodreads")

internal fun earnsSourceReward(id: String, wasEnabled: Boolean, isEnabled: Boolean) =
    !wasEnabled && isEnabled && id in rewardSources

internal class FrogRewards(context: Context) {
    val preferences = context.applicationContext.getSharedPreferences("frog_rewards_v1", Context.MODE_PRIVATE)
    val earned: Set<FrogReward> get() {
        val saved = preferences.all
        return FrogReward.entries.filterTo(mutableSetOf()) { saved[it.name] == true }
    }

    // Separate keys mean concurrent library, listening and discovery writes cannot overwrite each other.
    fun earn(reward: FrogReward) {
        if (preferences.all[reward.name] != true) preferences.edit().putBoolean(reward.name, true).apply()
    }

    fun credit(progress: FrogProgress) {
        val newAwards = progress.unlocked() - earned
        if (newAwards.isNotEmpty()) {
            val editor = preferences.edit()
            newAwards.forEach { editor.putBoolean(it.name, true) }
            editor.apply()
        }
    }
}
