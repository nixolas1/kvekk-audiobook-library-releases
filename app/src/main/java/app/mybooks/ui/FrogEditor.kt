package app.mybooks.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.mybooks.R
import app.mybooks.data.FrogProgress
import app.mybooks.data.FrogReward
import app.mybooks.data.ListeningActivityRepository
import java.time.LocalDate

@Composable
internal fun rememberFrogAvatar(store: FrogAvatarStore): FrogAvatar {
    var avatar by remember(store) { mutableStateOf(store.read()) }
    DisposableEffect(store) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> avatar = store.read() }
        store.preferences.registerOnSharedPreferenceChangeListener(listener)
        store.rewards.preferences.registerOnSharedPreferenceChangeListener(listener)
        avatar = store.read()
        onDispose {
            store.preferences.unregisterOnSharedPreferenceChangeListener(listener)
            store.rewards.preferences.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }
    return avatar
}

@Composable
internal fun FrogProfileRow(
    avatar: FrogAvatar,
    store: FrogAvatarStore,
    activity: ListeningActivityRepository,
    onSaved: (FrogAvatar) -> Unit = {},
) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val description = avatar.description()
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp))
            .testTag("frog-edit").semantics { stateDescription = description }
            .clickable(role = Role.Button) { editing = true }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FrogPortraitView(avatar, Modifier.size(width = 56.dp, height = 48.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.frog_customize), fontWeight = FontWeight.Medium)
            Text(description, color = Muted, fontSize = 12.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.Edit, null, tint = MaterialTheme.colorScheme.primary)
    }
    if (editing) FrogEditor(avatar, store, activity, onCancel = { editing = false }) {
        onSaved(it)
        editing = false
    }
}

@Composable
private fun FrogAvatar.description(): String = FrogPart.entries.map { this[it] }
    .filterNot { it == FrogChoice.NOHAT || it == FrogChoice.NOGLASSES || it == FrogChoice.NONECK }
    .map { stringResource(it.label) }.joinToString(", ")

/** Re-read the local date on foreground and calendar broadcasts. No polling timer. */
@Composable
private fun rememberFrogDay(): LocalDate {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var today by remember { mutableStateOf(LocalDate.now()) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { today = LocalDate.now() }
    }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { today = LocalDate.now() }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    return today
}

@Composable
private fun FrogEditor(
    initial: FrogAvatar, store: FrogAvatarStore, activity: ListeningActivityRepository,
    onCancel: () -> Unit, onSaved: (FrogAvatar) -> Unit,
) {
    val rewards = store.rewards
    var earned by remember(rewards) { mutableStateOf(rewards.earned) }
    DisposableEffect(rewards) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> earned = rewards.earned }
        rewards.preferences.registerOnSharedPreferenceChangeListener(listener)
        earned = rewards.earned
        onDispose { rewards.preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    // Flush any confirmed interval still inside the ledger's normal batching window.
    LaunchedEffect(activity) { runCatching { activity.checkpoint() } }
    val progress by activity.frogProgress.collectAsStateWithLifecycle()
    val ledger by activity.state.collectAsStateWithLifecycle()
    val status = when {
        ledger.error != null -> stringResource(R.string.frog_listen_unavailable)
        !ledger.enabled -> stringResource(R.string.frog_listen_paused)
        else -> null
    }
    var encoded by rememberSaveable { mutableStateOf(initial.stored()) }
    val draft = remember(encoded, earned) { FrogAvatar.restore(encoded, earned) }
    var part by rememberSaveable { mutableStateOf(FrogPart.TYPE) }
    var preview by rememberSaveable { mutableStateOf<FrogChoice?>(null) }
    var achievements by rememberSaveable { mutableStateOf(false) }
    val displayed = preview?.let(draft::selecting) ?: draft
    val available = displayed.isAvailable(earned)
    LaunchedEffect(available, preview) {
        if (available && preview != null) { encoded = displayed.stored(); preview = null }
    }
    fun choose(choice: FrogChoice) {
        part = choice.part
        if (choice.available(earned)) {
            encoded = draft.selecting(choice).stored()
            preview = null
        } else preview = choice
        achievements = false
    }
    Dialog(
        onDismissRequest = { if (achievements) achievements = false else onCancel() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        SheetSystemBars()
        val day = rememberFrogDay()
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                if (achievements) {
                    FrogAchievements(earned, progress, status, draft, onBack = { achievements = false }, onChoose = ::choose)
                } else Column(Modifier.widthIn(max = 840.dp).fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onCancel, modifier = Modifier.testTag("frog-cancel")) { Text(stringResource(R.string.frog_cancel)) }
                        Text(stringResource(R.string.frog_editor), Modifier.weight(1f).semantics { heading() },
                            textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
                        Button(onClick = { if (store.save(displayed)) onSaved(displayed) },
                            enabled = available, modifier = Modifier.testTag("frog-save")) { Text(stringResource(R.string.frog_save)) }
                    }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val wide = maxWidth >= 570.dp && maxWidth > maxHeight
                        val stageWidth = if (wide) maxWidth * .42f else maxWidth
                        val stageHeight = if (wide) maxHeight else (maxHeight * .45f).coerceIn(164.dp, 350.dp)
                        val showRecord = stageWidth >= 346.dp && stageHeight >= 300.dp && status == null && progress.bestRun > 0
                        val stage: @Composable (Modifier) -> Unit = { modifier ->
                            FrogStage(displayed, progress, day, status, modifier,
                                record = if (showRecord) progress.recordText(earned) else null, compact = stageWidth < 310.dp,
                                onReset = { encoded = FrogAvatar.original.stored(); preview = null },
                                onShuffle = { encoded = draft.randomized(earned).stored(); preview = null },
                                onAchievements = { achievements = true })
                        }
                        val options: @Composable (Modifier) -> Unit = { modifier ->
                            FrogOptions(part, draft, preview, progress, status, earned, modifier,
                                onPart = { part = it; preview = null }, onChoose = ::choose,
                                onStopPreview = { preview = null })
                        }
                        if (wide) {
                            Row(Modifier.fillMaxSize()) {
                                stage(Modifier.weight(.42f).fillMaxHeight())
                                options(Modifier.weight(.58f).fillMaxHeight())
                            }
                        } else {
                            Column(Modifier.fillMaxSize()) {
                                stage(Modifier.fillMaxWidth().height(stageHeight))
                                options(Modifier.weight(1f).fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FrogStage(
    look: FrogAvatar, progress: FrogProgress, day: LocalDate, status: String?, modifier: Modifier,
    record: String?, compact: Boolean,
    onReset: () -> Unit, onShuffle: () -> Unit, onAchievements: () -> Unit,
) {
    val description = look.description()
    val label = stringResource(R.string.frog_preview)
    val streak = remember(progress, day) { progress.streak(day) }
    val lift = remember { Animatable(0f) }
    val motion = rememberFrogMotionAllowed()
    var previous by remember { mutableStateOf(look) }
    LaunchedEffect(look) {
        val changed = previous != look
        previous = look
        lift.snapTo(0f)
        if (motion && changed) {
            lift.animateTo(6f, tween(85))
            lift.animateTo(0f, tween(125))
        }
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        FrogPortraitView(look, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)
            .graphicsLayer { translationY = -lift.value.dp.toPx() }
            .testTag("frog-preview").semantics { contentDescription = label; stateDescription = description }, onLily = true)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onShuffle, modifier = Modifier.testTag("frog-randomize")) {
                Icon(Icons.Rounded.Shuffle, null, Modifier.size(19.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.frog_shuffle))
            }
            TextButton(onClick = onReset, modifier = Modifier.testTag("frog-reset")) { Text(stringResource(R.string.frog_reset)) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).testTag("frog-streak").semantics(mergeDescendants = true) {}) {
                if (status != null) {
                    Text(status, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text(if (streak.days == 0) stringResource(R.string.frog_streak_new) else stringResource(R.string.frog_streak, streak.days),
                        style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(if (streak.todayMet) R.string.frog_today_met else R.string.frog_today_goal),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val achievements = stringResource(R.string.frog_achievements)
            if (compact) {
                IconButton(onClick = onAchievements, modifier = Modifier.testTag("frog-achievements")) {
                    Icon(Icons.Rounded.EmojiEvents, achievements, tint = MaterialTheme.colorScheme.primary)
                }
            } else {
                TextButton(onClick = onAchievements, contentPadding = PaddingValues(horizontal = 4.dp),
                    modifier = Modifier.testTag("frog-achievements")) {
                    Icon(Icons.Rounded.EmojiEvents, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(achievements)
                }
            }
        }
        if (record != null) Text(record, Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun FrogOptions(
    part: FrogPart, draft: FrogAvatar, preview: FrogChoice?, progress: FrogProgress, status: String?,
    earned: Set<FrogReward>, modifier: Modifier, onPart: (FrogPart) -> Unit,
    onChoose: (FrogChoice) -> Unit, onStopPreview: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            FrogPart.entries.forEach { option ->
                val label = stringResource(option.label)
                val selected = part == option
                Box(Modifier.weight(1f).heightIn(min = 48.dp)
                    .testTag("frog-part-${option.name.lowercase()}")
                    .selectable(selected, role = Role.Tab, onClick = { onPart(option) })
                    .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    Text(if (option == FrogPart.NECKWEAR) stringResource(R.string.frog_neck_short) else label,
                        color = if (selected) colors.primary else colors.onSurfaceVariant, textAlign = TextAlign.Center,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.clearAndSetSemantics {})
                    if (selected) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth(.7f).height(3.dp)
                        .background(colors.primary, MaterialTheme.shapes.small))
                }
            }
        }
        HorizontalDivider()
        val reward = preview?.reward
        if (preview != null && reward != null && reward !in earned) {
            FrogLockNotice(preview, reward, progress, status, onStopPreview)
        }
        key(part) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(84.dp), modifier = Modifier.fillMaxSize().selectableGroup().testTag("frog-options"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(part.choices, key = { it.name }) { choice ->
                    FrogOption(choice, draft, choice == (preview ?: draft[part]), choice.available(earned)) { onChoose(choice) }
                }
            }
        }
    }
}

@Composable
private fun FrogOption(choice: FrogChoice, draft: FrogAvatar, selected: Boolean, available: Boolean, onChoose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.medium
    val label = stringResource(choice.label)
    val state = when {
        !available -> stringResource(R.string.frog_locked)
        choice.reward != null -> stringResource(R.string.frog_earned)
        else -> null
    }
    val previewLabel = if (available) null else stringResource(R.string.frog_preview_lock)
    val decoration = if (selected) Modifier.background(colors.primaryContainer, shape).border(2.dp, colors.primary, shape) else Modifier
    Box(Modifier.fillMaxWidth().clip(shape).then(decoration)
        .testTag("frog-choice-${choice.name.lowercase()}")
        .selectable(selected, role = Role.RadioButton, onClick = onChoose)
        .semantics {
            if (state != null) stateDescription = state
            if (previewLabel != null) onClick(label = previewLabel, action = null)
        }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (choice.part == FrogPart.COLOR) {
                val paint = frogPaint(choice)
                Canvas(Modifier.size(52.dp)) {
                    drawCircle(colors.outline.copy(alpha = .6f), size.minDimension * .44f)
                    drawCircle(paint.shadow, size.minDimension * .42f)
                    drawCircle(paint.skin, size.minDimension * .39f, center - Offset(0f, size.height * .034f))
                }
            } else {
                FrogPortraitView(draft.selecting(choice), Modifier.size(width = 72.dp, height = 56.dp))
            }
            Spacer(Modifier.height(4.dp))
            Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium,
                color = if (selected) colors.onPrimaryContainer else colors.onSurface)
        }
        val mark = when {
            !available -> Icons.Rounded.Lock
            selected -> Icons.Rounded.CheckCircle
            else -> null
        }
        if (mark != null) Icon(mark, null, tint = if (selected) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(16.dp))
    }
}
