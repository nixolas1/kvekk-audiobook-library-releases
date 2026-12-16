package app.mybooks.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.mybooks.R
import app.mybooks.data.FrogGoal
import app.mybooks.data.FrogProgress
import app.mybooks.data.FrogReward

@Composable
internal fun FrogProgress.recordText(earned: Set<FrogReward>): String {
    val next = nextStreak(earned)
    val record = pluralStringResource(R.plurals.frog_best, bestRun, bestRun)
    return if (next == null) record else stringResource(R.string.frog_best_next, record, next.target)
}

@Composable
private fun FrogReward.requirement(): String = when (goal) {
    FrogGoal.STREAK -> stringResource(R.string.frog_reward_streak, target)
    FrogGoal.MINUTES -> if (target < 60) stringResource(R.string.frog_reward_minutes, target)
        else stringResource(R.string.frog_reward_hours, target / 60)
    FrogGoal.BOOKS -> if (target == 1) stringResource(R.string.frog_reward_book)
        else stringResource(R.string.frog_reward_books, target)
    FrogGoal.LIST -> stringResource(R.string.frog_reward_list)
    FrogGoal.BOOKMARK -> stringResource(R.string.frog_reward_bookmark)
    FrogGoal.SOURCE -> stringResource(R.string.frog_reward_source)
}

@Composable
private fun FrogReward.progressText(progress: FrogProgress, status: String?): String? = when (goal) {
    FrogGoal.STREAK -> status ?: stringResource(R.string.frog_reward_days_count, progress.bestRun, target)
    FrogGoal.MINUTES -> status ?: stringResource(R.string.frog_reward_minutes_count, progress.minutes, target)
    FrogGoal.BOOKS -> status ?: pluralStringResource(R.plurals.frog_reward_books_count, target, progress.books, target)
    else -> null
}

@Composable
internal fun FrogLockNotice(
    choice: FrogChoice, reward: FrogReward, progress: FrogProgress, status: String?, onClose: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().testTag("frog-locked")) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Rounded.Lock, null, Modifier.size(18.dp))
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                val line = listOfNotNull(stringResource(choice.label), reward.progressText(progress, status)).joinToString(" · ")
                Text(line, style = MaterialTheme.typography.labelLarge)
                Text(reward.requirement(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onClose, modifier = Modifier.testTag("frog-stop-preview")) {
                Icon(Icons.Rounded.Close, stringResource(R.string.frog_close_preview))
            }
        }
    }
}

@Composable
internal fun FrogAchievements(
    earned: Set<FrogReward>, progress: FrogProgress, status: String?, draft: FrogAvatar,
    onBack: () -> Unit, onChoose: (FrogChoice) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.widthIn(max = 600.dp).fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("frog-achievements-back")) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.frog_back))
            }
            Text(stringResource(R.string.frog_achievements), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() })
        }
        LazyColumn(Modifier.fillMaxWidth().testTag("frog-rewards"), contentPadding = PaddingValues(bottom = 16.dp)) {
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.frog_awards_count, earned.size, FrogReward.entries.size),
                        style = MaterialTheme.typography.titleMedium)
                    Text(status ?: progress.recordText(earned), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.frog_achievement_info), style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant)
                }
                HorizontalDivider()
            }
            items(FrogReward.entries, key = { it.name }) { reward ->
                val choice = FrogChoice.entries.first { it.reward == reward }
                val unlocked = reward in earned
                val label = stringResource(if (unlocked) R.string.frog_earned else R.string.frog_locked)
                Row(Modifier.fillMaxWidth().testTag("frog-reward-${choice.name.lowercase()}")
                    .clickable(role = Role.Button, onClick = { onChoose(choice) })
                    .semantics { stateDescription = label }.padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FrogPortraitView(draft.selecting(choice), Modifier.size(width = 56.dp, height = 48.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(choice.label), style = MaterialTheme.typography.titleSmall)
                        Text(reward.requirement(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                        if (unlocked) Text(label, style = MaterialTheme.typography.labelMedium, color = colors.primary)
                        else reward.progressText(progress, status)?.let { detail ->
                            Text(detail, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                            if (status == null) LinearProgressIndicator(
                                progress = { (progress.amount(reward).toFloat() / reward.target).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                            )
                        }
                    }
                    Icon(if (unlocked) Icons.Rounded.CheckCircle else Icons.Rounded.Lock, null, Modifier.size(20.dp),
                        tint = if (unlocked) colors.primary else colors.onSurfaceVariant)
                }
            }
        }
    }
}
