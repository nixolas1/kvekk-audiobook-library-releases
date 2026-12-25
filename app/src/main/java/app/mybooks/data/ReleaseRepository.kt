package app.mybooks.data

import android.content.Context
import app.mybooks.releases.ReleaseAlarmReceiver
import app.mybooks.releases.FollowReleaseJobService
import app.mybooks.sources.*
import java.time.LocalDate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class ReleaseState(
    val entries: List<ReleaseEntry> = emptyList(),
    val suspendedEntries: List<ReleaseEntry> = emptyList(),
    val reminders: Set<String> = emptySet(),
    val hidden: Set<String> = emptySet(),
    val delivered: Set<String> = emptySet(),
    val revealed: Set<String> = emptySet(),
    val eligible: Set<String> = emptySet(),
    val followBaseline: Set<String> = emptySet(),
    val subscribedFollows: Set<String> = emptySet(),
    val followAlertDelivered: Set<String> = emptySet(),
    val initialized: Boolean = false,
)

/** Separate local state: observing a release never changes library membership or progress. */
class ReleaseRepository(context: Context) {
    private val context = context.applicationContext
    private val prefs = this.context.getSharedPreferences("release-agenda-v1", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private fun read(): ReleaseState = runCatching { json.decodeFromString<ReleaseState>(prefs.getString("state", null) ?: "{}") }.getOrDefault(ReleaseState())
    private val mutableState = MutableStateFlow(read())
    val state: StateFlow<ReleaseState> = mutableState
    private val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> mutableState.value = read() }
    init { prefs.registerOnSharedPreferenceChangeListener(listener) }

    private fun change(block: (ReleaseState) -> ReleaseState): Boolean = synchronized(lock) {
        val updated = block(read())
        check(prefs.edit().putString("state", json.encodeToString(updated)).commit()) { "Could not save release choices" }
        mutableState.value = updated
        val scheduled = ReleaseAlarmReceiver.schedule(context, updated)
        FollowReleaseJobService.reconcile(context, updated)
        scheduled
    }

    /** Call with the complete current cached candidate pool; a partial refresh is not source removal. */
    fun observe(candidates: List<CatalogBook>, saved: List<Book>, follows: List<Follow>, region: String, checkedAt: Long = System.currentTimeMillis()) = change { old ->
        val projected = releaseEntries(candidates, saved, follows, region, checkedAt)
        observeReleases(old, retainAwaitedReleaseEntries(old, projected, candidates, follows, region, checkedAt), follows, LocalDate.now())
    }

    /** Merge freshly refreshed subscribed targets without wiping unsubscribed follows, listened authors, or failed targets. */
    fun observeSubscribedRefresh(
        refreshedTargets: List<DiscoveryTarget>,
        candidates: List<CatalogBook>,
        saved: List<Book>,
        follows: List<Follow>,
        region: String,
        checkedAt: Long = System.currentTimeMillis(),
    ) = change { old ->
        observeSubscribedReleases(old, refreshedTargets, candidates, saved, follows, region, checkedAt, LocalDate.now())
    }

    /** Disable delivery immediately when market/source scope changes, retaining the saved choice. */
    fun reconcileScope(enabledSources: Set<String>, region: String, follows: List<Follow>) = change { old ->
        reconcileReleaseScope(old, enabledSources, region, follows)
    }

    fun setFollowSubscribed(target: DiscoveryTarget, enabled: Boolean): Boolean {
        val today = LocalDate.now()
        change { old -> subscribeFollow(old, target, enabled, today) }
        return true
    }

    fun setReminder(key: String, enabled: Boolean) = change { old ->
        val entry = old.entries.firstOrNull { it.key == key }
        require(!enabled || entry?.day?.let { !it.isBefore(LocalDate.now()) } == true) { "A future exact date is required" }
        old.copy(reminders = if (enabled) old.reminders + key else old.reminders - key,
            eligible = if (enabled && entry != null) old.eligible + releaseEventKey(entry) else old.eligible)
    }
    /** A confirmation means a newly enabled choice was persisted and an OS alarm accepted. */
    fun activateReminder(key: String): Boolean = synchronized(lock) {
        if (key in read().reminders) return@synchronized false
        val scheduled = setReminder(key, true)
        val saved = read()
        scheduled && app.mybooks.releases.nextReleaseReminder(saved.copy(entries = saved.entries.filter { it.key == key }), LocalDate.now()) != null
    }
    fun hide(key: String) = change { it.copy(hidden = it.hidden + key) }
    fun acknowledgeReveal(keys: List<String>) = change { old -> acknowledgeReleaseReveal(old, keys) }
    fun pendingReveal(today: LocalDate = LocalDate.now()): List<ReleaseEntry> = releaseRevealEntries(read(), today)
    fun reconcile() {
        synchronized(lock) {
            mutableState.value = read()
            ReleaseAlarmReceiver.schedule(context, mutableState.value)
            FollowReleaseJobService.reconcile(context, mutableState.value)
        }
    }
    /** Delivery is acknowledged only after notify succeeds; denied permission leaves the in-app choice intact. */
    fun acknowledgeDelivery(events: Set<String>) = change { it.copy(delivered = it.delivered + events) }
    fun acknowledgeFollowDelivery(entries: List<ReleaseEntry>) = change { old ->
        acknowledgeFollowDelivery(old, entries)
    }
    companion object { private val lock = Any() }
}

fun releaseWorkEventKey(entry: ReleaseEntry): String = "work:${entry.workKey}:${entry.region}:day:${entry.date.orEmpty()}"

fun releaseEventKey(entry: ReleaseEntry): String = "${entry.key}:day:${entry.date.orEmpty()}"

fun releaseRevealEntries(state: ReleaseState, today: LocalDate): List<ReleaseEntry> = state.entries.filter { entry ->
    val event = releaseEventKey(entry)
    entry.key !in state.hidden && event in state.eligible && event !in state.revealed && releaseWorkEventKey(entry) !in state.revealed &&
        (entry.explicitFollow || entry.key in state.reminders) && entry.day?.let { !it.isAfter(today) && !it.isBefore(today.minusDays(7)) } == true
}.distinctBy { it.workKey }.take(20)

/** System delivery never replays earlier days after offline recovery. */
fun releaseNotificationEntries(state: ReleaseState, today: LocalDate): List<ReleaseEntry> = state.entries.filter { entry ->
    entry.key !in state.hidden && entry.day == today && releaseEventKey(entry) !in state.delivered && releaseWorkEventKey(entry) !in state.delivered &&
        (entry.key in state.reminders || entryMatchesSubscribedFollow(state, entry))
}.distinctBy { it.workKey }

fun entryMatchesSubscribedFollow(state: ReleaseState, entry: ReleaseEntry): Boolean = state.subscribedFollows.any { key ->
    val split = key.indexOf(':')
    if (split <= 0) false else matchesDiscoveryTarget(entry.book, DiscoveryTarget(key.substring(0, split), key.substring(split + 1)))
}

fun followAlertEventKey(entry: ReleaseEntry): String = "follow:${releaseEventKey(entry)}"

fun followWorkAlertEventKey(entry: ReleaseEntry): String = "follow:${releaseWorkEventKey(entry)}"

fun subscribeFollow(old: ReleaseState, target: DiscoveryTarget, enabled: Boolean, today: LocalDate): ReleaseState {
    val key = target.key
    if (!enabled) return old.copy(subscribedFollows = old.subscribedFollows - key)
    val baseline = old.entries.filter { matchesDiscoveryTarget(it.book, target) && it.key !in old.hidden }
        .flatMap { listOf(followAlertEventKey(it), followWorkAlertEventKey(it)) }.toSet()
    return old.copy(subscribedFollows = old.subscribedFollows + key, followAlertDelivered = old.followAlertDelivered + baseline)
}

fun acknowledgeFollowDelivery(old: ReleaseState, entries: List<ReleaseEntry>): ReleaseState {
    val works = entries.map { it.workKey to it.region }.toSet()
    val acknowledged = (entries + old.entries.filter { (it.workKey to it.region) in works })
        .flatMap { listOf(followAlertEventKey(it), followWorkAlertEventKey(it)) }
    return old.copy(followAlertDelivered = old.followAlertDelivered + acknowledged)
}

fun followAlertEntries(
    state: ReleaseState,
    follows: List<Follow>,
    today: LocalDate,
    languageFilter: LanguageFilter = LanguageFilter(),
): List<ReleaseEntry> {
    val active = discoveryFollows(follows).filter { it.key in state.subscribedFollows }
    return state.entries.filter { entry ->
        entry.key !in state.hidden &&
            languageFilter.allows(entry.book) &&
            active.any { matchesDiscoveryTarget(entry.book, it) } &&
            followAlertEventKey(entry) !in state.followAlertDelivered &&
            followWorkAlertEventKey(entry) !in state.followAlertDelivered &&
            (entry.day?.let { !it.isBefore(today.minusDays(30)) } == true ||
                entry.precision == ReleaseDatePrecision.MONTH && entry.date?.let { runCatching {
                    java.time.YearMonth.parse(it).isAfter(java.time.YearMonth.from(today))
                }.getOrDefault(false) } == true)
    }.distinctBy { it.workKey }
}

/** Merge freshly refreshed subscribed targets without wiping unsubscribed follows, listened authors, or failed targets. */
fun observeSubscribedReleases(
    old: ReleaseState,
    refreshedTargets: List<DiscoveryTarget>,
    candidates: List<CatalogBook>,
    saved: List<Book>,
    follows: List<Follow>,
    region: String,
    checkedAt: Long,
    today: LocalDate,
): ReleaseState {
    val projected = releaseEntries(candidates, saved, follows, region, checkedAt)
    val retained = retainAwaitedReleaseEntries(old, projected, candidates, follows, region, checkedAt)
    val refreshedKeys = refreshedTargets.map { it.key }.toSet()
    val otherFollows = discoveryFollows(follows).filter { it.key !in refreshedKeys }
    val listenedAuthors = saved.filter(PersonalDiscovery::hasListened)
        .flatMap { LocalRecommender.authorsOf(it.author) }
        .map(::discoveryName)
        .filter { it.isNotBlank() && it != "unknown author" }
        .toSet()
    val preserved = old.entries.filter { prior ->
        prior.region != region ||
            refreshedTargets.none { matchesDiscoveryTarget(prior.book, it) } ||
            otherFollows.any { matchesDiscoveryTarget(prior.book, it) } ||
            LocalRecommender.authorsOf(prior.book.author).any { discoveryName(it) in listenedAuthors }
    }
    val merged = (retained + preserved).distinctBy { it.key }
    return observeReleases(old, merged, follows, today)
}

/** Pure transition used by refresh and tests; first observation/follow is a silent baseline. */
fun observeReleases(old: ReleaseState, entries: List<ReleaseEntry>, follows: List<Follow>, today: LocalDate): ReleaseState {
    val targets = discoveryFollows(follows)
    val currentFollows = targets.map { it.key }.toSet()
    val newFollow = currentFollows - old.followBaseline
    val eligible = old.eligible.toMutableSet()
    val revealed = old.revealed.toMutableSet()
    entries.forEach { entry ->
        val event = releaseEventKey(entry)
        val isNewFollow = targets.any { it.key in newFollow && matchesDiscoveryTarget(entry.book, it) }
        val baseline = !old.initialized || isNewFollow
        if (baseline && entry.day?.let { !it.isAfter(today) } == true) revealed += event
        // Future dates baseline silently now but can become eligible on their actual scheduled day.
        if (entry.explicitFollow && entry.day != null && (!baseline || entry.day!!.isAfter(today))) eligible += event
    }
    return old.copy(entries = entries, eligible = eligible, revealed = revealed, initialized = true, followBaseline = currentFollows)
}

/** Coalesce only editions of the presented work in the same market on the same effective day. */
fun acknowledgeReleaseReveal(state: ReleaseState, keys: List<String>): ReleaseState {
    val presentedEvents = state.entries.filter { it.key in keys }.map(::releaseWorkEventKey).toSet()
    val acknowledged = state.entries.filter { releaseWorkEventKey(it) in presentedEvents }
    return state.copy(revealed = state.revealed + acknowledged.flatMap { listOf(releaseEventKey(it), releaseWorkEventKey(it)) })
}

/** A bounded discovery query is not proof that an individually awaited recording disappeared.
 * Scope reconciliation removes disabled providers/markets first; an observed date removal still suspends it. */
fun retainAwaitedReleaseEntries(old: ReleaseState, projected: List<ReleaseEntry>, candidates: List<CatalogBook>,
    follows: List<Follow>, region: String, checkedAt: Long): List<ReleaseEntry> {
    val targets = discoveryFollows(follows)
    val awaited = old.entries.filter { it.key in old.reminders && it.region == region }.map { prior ->
        val candidate = candidates.firstOrNull { it.sourceId == prior.book.sourceId && it.id == prior.book.id && hasReleaseProvenance(it, region) }
        val followed = targets.any { matchesDiscoveryTarget(candidate ?: prior.book, it) }
        if (candidate == null) prior.copy(explicitFollow = followed, reason = if (followed) prior.reason else "Awaiting this title")
        else prior.copy(book = candidate.copy(audioUrl = null), date = candidate.releaseDate,
            precision = if (candidate.releaseDate == null && prior.date != null) ReleaseDatePrecision.REMOVED else releasePrecision(candidate.releaseDate),
            checkedAt = checkedAt, explicitFollow = followed, reason = if (followed) prior.reason else "Awaiting this title")
    }
    return (projected + awaited).distinctBy { it.key }
}

/** Keep observations for notification identity without allowing inactive markets/providers to alert. */
fun reconcileReleaseScope(old: ReleaseState, enabledSources: Set<String>, region: String, follows: List<Follow>): ReleaseState {
    val targets = discoveryFollows(follows)
    val all = (old.entries + old.suspendedEntries).distinctBy { it.key }
        .map { entry -> entry.copy(explicitFollow = targets.any { matchesDiscoveryTarget(entry.book, it) }) }
    val (active, suspended) = all.partition { it.region == region && it.book.sourceId in enabledSources }
    return old.copy(entries = active, suspendedEntries = suspended,
        subscribedFollows = old.subscribedFollows.intersect(targets.map { it.key }.toSet()))
}
fun releaseEntryForNotification(state: ReleaseState, key: String): ReleaseEntry? =
    (state.entries + state.suspendedEntries).firstOrNull { it.key == key }
