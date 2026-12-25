package app.mybooks.ui

import android.content.Context
import androidx.annotation.StringRes
import app.mybooks.R
import app.mybooks.data.FrogReward
import app.mybooks.data.FrogRewards
import kotlin.random.Random

internal enum class FrogPart(@StringRes val label: Int) {
    TYPE(R.string.frog_part_type), COLOR(R.string.frog_part_color), MOOD(R.string.frog_part_mood),
    HAT(R.string.frog_part_hat), GLASSES(R.string.frog_part_glasses), NECKWEAR(R.string.frog_part_neckwear);

    val choices get() = FrogChoice.entries.filter { it.part == this }
}

internal enum class FrogChoice(
    val part: FrogPart,
    @StringRes val label: Int,
    val reward: FrogReward? = null,
) {
    POND(FrogPart.TYPE, R.string.frog_choice_pond),
    SPECKLED(FrogPart.TYPE, R.string.frog_choice_speckled),
    TREE(FrogPart.TYPE, R.string.frog_choice_tree),
    TIGER(FrogPart.TYPE, R.string.frog_choice_tiger, FrogReward.STREAK_3),
    HORNED(FrogPart.TYPE, R.string.frog_choice_horned, FrogReward.STREAK_14),
    STARRY(FrogPart.TYPE, R.string.frog_choice_starry, FrogReward.STREAK_30),

    LEAF(FrogPart.COLOR, R.string.frog_choice_leaf),
    MINT(FrogPart.COLOR, R.string.frog_choice_mint),
    SKY(FrogPart.COLOR, R.string.frog_choice_sky),
    PEACH(FrogPart.COLOR, R.string.frog_choice_peach),
    LILAC(FrogPart.COLOR, R.string.frog_choice_lilac),
    HONEY(FrogPart.COLOR, R.string.frog_choice_honey),
    CORAL(FrogPart.COLOR, R.string.frog_choice_coral),
    COCOA(FrogPart.COLOR, R.string.frog_choice_cocoa),
    LAGOON(FrogPart.COLOR, R.string.frog_choice_lagoon, FrogReward.MINUTES_5),
    ROSE(FrogPart.COLOR, R.string.frog_choice_rose, FrogReward.STREAK_2),
    BLUEBERRY(FrogPart.COLOR, R.string.frog_choice_blueberry, FrogReward.HOURS_2),
    MOONLIGHT(FrogPart.COLOR, R.string.frog_choice_moonlight, FrogReward.HOURS_10),

    HAPPY(FrogPart.MOOD, R.string.frog_choice_happy),
    GRIN(FrogPart.MOOD, R.string.frog_choice_grin),
    SLEEPY(FrogPart.MOOD, R.string.frog_choice_sleepy),
    WINK(FrogPart.MOOD, R.string.frog_choice_wink),
    CURIOUS(FrogPart.MOOD, R.string.frog_choice_curious),
    GRUMPY(FrogPart.MOOD, R.string.frog_choice_grumpy),
    SURPRISE(FrogPart.MOOD, R.string.frog_choice_surprise, FrogReward.FIRST_LIST),
    LOVE(FrogPart.MOOD, R.string.frog_choice_love, FrogReward.BOOK_1),
    CHEEKY(FrogPart.MOOD, R.string.frog_choice_cheeky, FrogReward.MINUTES_30),

    NOHAT(FrogPart.HAT, R.string.frog_choice_none),
    SPROUT(FrogPart.HAT, R.string.frog_choice_sprout),
    DAISY(FrogPart.HAT, R.string.frog_choice_daisy),
    BEANIE(FrogPart.HAT, R.string.frog_choice_beanie),
    HEADPHONES(FrogPart.HAT, R.string.frog_choice_headphones),
    CAP(FrogPart.HAT, R.string.frog_choice_cap),
    RIBBON(FrogPart.HAT, R.string.frog_choice_ribbon),
    STRAW(FrogPart.HAT, R.string.frog_choice_straw, FrogReward.ENABLE_SOURCE),
    MUSHROOM(FrogPart.HAT, R.string.frog_choice_mushroom, FrogReward.STREAK_7),
    BERET(FrogPart.HAT, R.string.frog_choice_beret, FrogReward.BOOKS_10),
    WIZARD(FrogPart.HAT, R.string.frog_choice_wizard, FrogReward.HOURS_100),
    CROWN(FrogPart.HAT, R.string.frog_choice_crown, FrogReward.STREAK_60),

    NOGLASSES(FrogPart.GLASSES, R.string.frog_choice_none),
    ROUND(FrogPart.GLASSES, R.string.frog_choice_round),
    SQUARE(FrogPart.GLASSES, R.string.frog_choice_square),
    HEARTS(FrogPart.GLASSES, R.string.frog_choice_hearts),
    GOGGLES(FrogPart.GLASSES, R.string.frog_choice_goggles),
    MONOCLE(FrogPart.GLASSES, R.string.frog_choice_monocle, FrogReward.HOURS_50),

    NONECK(FrogPart.NECKWEAR, R.string.frog_choice_none),
    BOWTIE(FrogPart.NECKWEAR, R.string.frog_choice_bowtie),
    SCARF(FrogPart.NECKWEAR, R.string.frog_choice_scarf),
    BELL(FrogPart.NECKWEAR, R.string.frog_choice_bell),
    PEARLS(FrogPart.NECKWEAR, R.string.frog_choice_pearls, FrogReward.FIRST_BOOKMARK),
    BANDANA(FrogPart.NECKWEAR, R.string.frog_choice_bandana, FrogReward.BOOKS_3);

    fun available(earned: Set<FrogReward>) = reward == null || reward in earned
}

/** One independent choice per part. The first option in each part is always free. */
@ConsistentCopyVisibility
internal data class FrogAvatar private constructor(private val choices: List<FrogChoice>) {
    operator fun get(part: FrogPart) = choices[part.ordinal]
    fun selecting(choice: FrogChoice) = FrogAvatar(choices.map { if (it.part == choice.part) choice else it })
    fun isAvailable(earned: Set<FrogReward>) = choices.all { it.available(earned) }
    fun stored() = choices.joinToString("|", prefix = "v1|") { it.name.lowercase() }

    fun randomized(earned: Set<FrogReward>, random: Random = Random.Default): FrogAvatar {
        val result = FrogAvatar(FrogPart.entries.map { part -> part.choices.filter { it.available(earned) }.random(random) })
        return if (result != this) result else result.selecting(
            FrogPart.COLOR.choices.first { it != this[FrogPart.COLOR] && it.available(earned) })
    }

    companion object {
        val original = FrogAvatar(FrogPart.entries.map { it.choices.first() })

        fun restore(value: String?, earned: Set<FrogReward>): FrogAvatar {
            val fields = value?.split('|', limit = FrogPart.entries.size + 2) ?: return original
            if (fields.size != FrogPart.entries.size + 1 || fields.first() != "v1") return original
            return FrogAvatar(FrogPart.entries.map { part ->
                part.choices.firstOrNull { it.name.lowercase() == fields[part.ordinal + 1] && it.available(earned) }
                    ?: original[part]
            })
        }
    }
}

internal class FrogAvatarStore(context: Context) {
    val rewards = FrogRewards(context)
    internal val preferences = context.applicationContext.getSharedPreferences("frog_appearance", Context.MODE_PRIVATE)

    fun read() = FrogAvatar.restore(preferences.all["look"] as? String, rewards.earned)

    fun save(look: FrogAvatar): Boolean {
        if (!look.isAvailable(rewards.earned)) return false
        val editor = preferences.edit()
        if (look == FrogAvatar.original) editor.remove("look") else editor.putString("look", look.stored())
        editor.apply()
        return true
    }
}
