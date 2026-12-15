package app.mybooks

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.mybooks.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Isolated QA seed for a manual walk through Library suggestions in the real app. Real book titles use offline website covers where available.
 * Blurbs, durations, follows, progress, sample readers and track metadata are constructed. The paused books share
 * a four-second tone to exercise the Continue shelf, not to test playback. Nothing here drives the UI, the network or a model.
 */
class LibrarySuggestionsJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val app get() = compose.activity.application as AudiobookApp
    private val prefix = "suggestions-seed-"

    private class Seed(val title: String, val author: String, val series: String?, val narrator: String, val cover: String?,
                       val durationMs: Long, val description: String, val addedDaysAgo: Int,
                       val minutesIn: Int = 0, val playedHoursAgo: Int = 0, val finished: Boolean = false)

    private fun length(hours: Int, minutes: Int): Long = (hours * 60 + minutes) * 60_000L

    private val seeds = listOf(
        Seed("Dungeon Crawler Carl", "Matt Dinniman", "Dungeon Crawler Carl #1", "Jeff Hays", "cover-0.jpg", length(13, 23),
            "An apocalypse turns into a reality show when an alien syndicate collapses Earth's buildings into a deadly dungeon. Carl and his ex-girlfriend's cat Princess Donut must fight, level up and charm a galaxy of viewers to survive. Funny, brutal and surprisingly heartfelt, with a sharp satirical edge.",
            addedDaysAgo = 30, minutesIn = 48, playedHoursAgo = 5),
        Seed("Carl’s Doomsday Scenario", "Matt Dinniman", "Dungeon Crawler Carl #2", "Jeff Hays", "cover-1.jpg", length(14, 12),
            "Carl and Princess Donut descend to the second floor, where the dungeon's factions want them dead and the audience wants more. A funny, fast-paced continuation with inventive puzzles, dark humour and a cat who learns to talk back.",
            addedDaysAgo = 29),
        Seed("The Dungeon Anarchist’s Cookbook", "Matt Dinniman", "Dungeon Crawler Carl #3", "Jeff Hays", "cover-2.jpg", length(14, 47),
            "On the third floor Carl finds a zine written by earlier crawlers and uses its tricks to spark a rebellion. The funniest and angriest book yet, mixing heist planning, political satire and increasingly absurd game mechanics.",
            addedDaysAgo = 28),
        Seed("All Systems Red", "Martha Wells", "The Murderbot Diaries #1", "Kevin R. Free", "cover-3.jpg", length(3, 17),
            "A SecUnit that has hacked its own governor module just wants to be left alone with its soap operas. Instead a survey on a distant planet turns into a mystery when the clients start dying. A wry, suspenseful space story about a security android that would rather not be a hero.",
            addedDaysAgo = 21, finished = true),
        Seed("Artificial Condition", "Martha Wells", "The Murderbot Diaries #2", "Kevin R. Free", "cover-4.jpg", length(3, 21),
            "Murderbot visits the mining facility where it once killed its crew, hoping to learn why, and poses as an augmented human consultant with a research transport that idolises it. A funny, thoughtful story about trauma, botany documentaries and not wanting to be touched.",
            addedDaysAgo = 21),
        Seed("Network Effect", "Martha Wells", "The Murderbot Diaries #5", "Kevin R. Free", "cover-5.jpg", length(12, 20),
            "When the humans Murderbot likes best are hijacked aboard a hostile ship, it has to rescue them and face the strange alien remnant it first met on that survey planet. A full-length space adventure that trades novella pacing for ship-to-ship combat and unwelcome feelings.",
            addedDaysAgo = 20),
        Seed("Rogue Protocol", "Martha Wells", "The Murderbot Diaries #3", "Kevin R. Free", "pick-0.jpg", length(3, 46),
            "On its way to meet a friend, Murderbot follows a mysterious message to an abandoned mining operation with a sinister secret. Another short, sharp space mystery in which the SecUnit pretends to be a human consultant and fails to avoid caring.",
            addedDaysAgo = 19),
        Seed("The Way of Kings", "Brandon Sanderson", "The Stormlight Archive #1", "Michael Kramer, Kate Reading", "cover-6.jpg", length(45, 39),
            "Kaladin, a soldier sold into slavery, and Shallan, on a desperate mission of her own, are caught in a war on a world scoured by hurricane-force storms. Epic fantasy about honour, oaths and magical armour, with a vast cast and a slow, rewarding build.",
            addedDaysAgo = 60, finished = true),
        Seed("Words of Radiance", "Brandon Sanderson", "The Stormlight Archive #2", "Michael Kramer, Kate Reading", "cover-7.jpg", length(48, 14),
            "Kaladin must protect the king he despises while Shallan studies under the heretic scholar Jasnah and uncovers the lost city of Urithiru. Epic fantasy that braids politics, magic and swords into a storm of an ending.",
            addedDaysAgo = 58, minutesIn = 70, playedHoursAgo = 74),
        Seed("Oathbringer", "Brandon Sanderson", "The Stormlight Archive #3", "Michael Kramer, Kate Reading", "pick-1.jpg", length(55, 7),
            "Dalinar Kholin rebuilds the Knights Radiant while struggling with the memories of his brutal past, and Shallan fractures under the weight of her secrets. Epic fantasy that digs into guilt, forgiveness and the cost of magical oaths.",
            addedDaysAgo = 55),
        Seed("Wind and Truth", "Brandon Sanderson", "The Stormlight Archive #5", "Michael Kramer, Kate Reading", "cover-8.jpg", length(61, 12),
            "The first arc of the Stormlight Archive reaches its climax as the contest of champions between Dalinar and Odium approaches. Epic fantasy on the grandest scale: knights, gods, magical swords and a decade of set pieces paying off.",
            addedDaysAgo = 3),
        Seed("Red Rising", "Pierce Brown", "Red Rising #1", "Tim Gerard Reynolds", "cover-9.jpg", length(12, 12),
            "Darrow is a Red, a miner beneath the surface of Mars, labouring so that the Golds can rule. After a betrayal he infiltrates their brutal academy to tear the Society apart from within. A fast, violent dystopian space opera about revolution.",
            addedDaysAgo = 14),
        Seed("Golden Son", "Pierce Brown", "Red Rising #2", "Tim Gerard Reynolds", "cover-10.jpg", length(15, 32),
            "Darrow, now a Gold, must keep his identity secret while the Society slides towards civil war and his enemies close in. A bigger, faster Red Rising novel full of space battles, political scheming and devastating betrayals.",
            addedDaysAgo = 13),
        Seed("Morning Star", "Pierce Brown", "Red Rising #3", "Tim Gerard Reynolds", "cover-11.jpg", length(24, 15),
            "Broken and imprisoned, Darrow must rise again to lead the lowColours against the Society. The bloody, triumphant end of the first trilogy, with a war that stretches from Mars to the moons of Jupiter.",
            addedDaysAgo = 12),
        Seed("Iron Gold", "Pierce Brown", "Red Rising #4", "Tim Gerard Reynolds", "pick-2.jpg", length(22, 30),
            "Ten years after the rising, the Republic is fragile and a new generation of Reds and Golds must decide what the revolution was for. A darker Red Rising novel with four narrators, space battles and no easy heroes.",
            addedDaysAgo = 11),
        Seed("Gideon the Ninth", "Tamsyn Muir", "The Locked Tomb #1", "Moira Quirk", "pick-3.jpg", length(16, 50),
            "Gideon Nav, swordfighter and unwilling servant of the Ninth House, is dragged by her nemesis Harrowhark to a locked palace where necromancers compete for sainthood. A funny, gothic and gory space fantasy of duels, skeletons and terrible dinner parties.",
            addedDaysAgo = 9),
        Seed("The Final Empire", "Brandon Sanderson", "Mistborn #1", "Michael Kramer", "pick-4.jpg", length(24, 40),
            "In a world ruled by the immortal Lord Ruler, where ash falls from the sky, street thief Vin discovers the powers of a Mistborn and joins a crew planning the impossible: to overthrow a god. Epic heist fantasy with a clever magic system built on metals.",
            addedDaysAgo = 90, finished = true),
        Seed("Project Hail Mary", "Andy Weir", null, "Ray Porter", "pick-5.jpg", length(16, 10),
            "A junior high science teacher wakes alone on a spaceship with no memory and two mysterious corpses for company. A funny, optimistic space adventure about saving the world with science, arithmetic and an unlikely alien friend.",
            addedDaysAgo = 40),
        // Short-story samples use the default cover. Durations are illustrative, as for the rest of this fixture.
        Seed("The Machine Stops", "E. M. Forster", null, "Sample reader", null, length(1, 12),
            "A mother and son imagine different futures for a society that lives underground.", addedDaysAgo = 52),
        Seed("The Star", "H. G. Wells", null, "Sample reader", null, length(0, 27),
            "Astronomers watch a distant visitor draw closer to Earth.", addedDaysAgo = 62),
        Seed("A Scandal in Bohemia", "Arthur Conan Doyle", null, "Sample reader", null, length(0, 54),
            "A royal client asks Sherlock Holmes to recover a photograph.", addedDaysAgo = 64, finished = true),
    )

    private val follows = listOf(
        Follow("author", "Brandon Sanderson"), Follow("author", "Martha Wells"), Follow("author", "Pierce Brown"),
        Follow("series", "The Stormlight Archive"), Follow("series", "The Murderbot Diaries"),
        Follow("narrator", "Michael Kramer"), Follow("narrator", "Tim Gerard Reynolds"))

    /** Intentionally retains only isolated QA data for a manual walk through the real Activity; the suggestions switch stays off. */
    @Test fun seedNativeLibrarySuggestions() { runBlocking {
        assumeTrue(app.packageName == "app.mybooks.redesignqa")
        app.welcome.finish(skipped = true)
        val now = System.currentTimeMillis()
        // Remove only this fixture's records; retain unrelated QA books, follows, grants and lists.
        app.library.dao.allBooks().filter { it.id.startsWith(prefix) }.forEach { app.library.dao.removeBook(it) }
        val fixturePrefs = app.getSharedPreferences("library-suggestions-fixture", 0)
        fixturePrefs.getStringSet("owned-follows", emptySet()).orEmpty()
            .forEach { app.library.dao.unfollow(Follow(it.substringBefore('|'), it.substringAfter('|'))) }
        app.preferences.update(app.preferences.state.value.copy(theme = ThemeMode.DARK, librarySort = LibrarySort.ADDED, librarySuggestions = false))
        app.getSharedPreferences("library_display", 0).edit().putBoolean("series", false).remove("excluded_source_ids").commit()
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val sound = File(app.filesDir, "suggestions-tone.wav")
        assets.open("playback-check.wav").use { input -> sound.outputStream().use(input::copyTo) }
        seeds.forEachIndexed { index, seed ->
            val cover = seed.cover?.let { asset ->
                val file = File(app.filesDir, "suggestions-$asset")
                assets.open("website-fixtures/$asset").use { input -> file.outputStream().use(input::copyTo) }
                file.toURI().toString()
            }
            app.library.dao.save(Book(id = "$prefix$index", title = seed.title, author = seed.author, series = seed.series, narrator = seed.narrator,
                description = seed.description, coverUrl = cover, addedAt = now - seed.addedDaysAgo * 86_400_000L,
                lastPlayedAt = if (seed.playedHoursAgo == 0) 0 else now - seed.playedHoursAgo * 3_600_000L, positionMs = seed.minutesIn * 60_000L,
                finished = seed.finished, durationMs = seed.durationMs,
                tracks = if (seed.minutesIn == 0) emptyList() else listOf(AudioTrack(sound.toURI().toString(), "QA sample tone", durationMs = seed.durationMs))))
        }
        val existing = app.library.dao.allFollows()
        follows.forEach { app.library.dao.follow(it) }
        fixturePrefs.edit().putStringSet("owned-follows", follows.filter { it !in existing }.map { "${it.kind}|${it.name}" }.toSet()).commit()
        val library = app.library.dao.allBooks().filter { it.id.startsWith(prefix) }
        assertEquals(seeds.size, library.size)
        assertTrue(library.count { it.durationMs in 1 until length(2, 0) } >= 3)
        assertTrue(library.count { !it.finished && it.positionMs > 0 } >= 2)
        assertTrue(library.count { !it.finished && it.durationMs in 1 until length(2, 0) } >= 2)
        assertTrue(library.any { !it.finished && it.positionMs == 0L && it.series == null })
        assertTrue(follows.all { it in app.library.dao.allFollows() })
        assertFalse(app.preferences.state.value.librarySuggestions)
    } }
}
