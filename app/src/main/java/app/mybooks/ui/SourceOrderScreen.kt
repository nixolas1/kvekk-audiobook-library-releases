package app.mybooks.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.mybooks.data.movedSourceOrder
import app.mybooks.data.orderSources
import app.mybooks.sources.SourceInfo
import kotlinx.coroutines.delay

/** The same Sources destination changes to compact reorder rows, keeping account actions out of the drag path. */
@Composable internal fun SourceOrderScreen(sources: List<SourceInfo>, order: List<String>, onUpdate: (List<String>) -> Unit, onReset: () -> Unit, onDone: (() -> Unit)? = null) {
    var localOrder by remember { mutableStateOf(order) }
    val ordered = orderSources(sources, localOrder) { it.id }
    val latestUpdate by rememberUpdatedState(onUpdate)
    val latestSources by rememberUpdatedState(sources)
    var dragged by remember { mutableStateOf<String?>(null) }
    var displacement by remember { mutableFloatStateOf(0f) }
    val list = rememberLazyListState()
    LaunchedEffect(order, dragged) { if (dragged == null) localOrder = order }
    val rowStep = with(LocalDensity.current) { 72.dp.toPx() }
    fun move(id: String, direction: Int): Boolean {
        val next = movedSourceOrder(latestSources.map { it.id }, localOrder, id, direction)
        if (next == localOrder) return false
        localOrder = next
        latestUpdate(next)
        return true
    }
    LaunchedEffect(dragged) {
        val id = dragged ?: return@LaunchedEffect
        while (true) {
            val info = list.layoutInfo
            val item = info.visibleItemsInfo.firstOrNull { it.key == id }
            if (item != null) {
                val center = item.offset + item.size / 2 + displacement
                val edge = rowStep
                val scroll = when {
                    center < info.viewportStartOffset + edge -> -16f
                    center > info.viewportEndOffset - edge -> 16f
                    else -> 0f
                }
                if (scroll != 0f) displacement += list.scrollBy(scroll)
                val direction = if (displacement > rowStep / 2) 1 else if (displacement < -rowStep / 2) -1 else 0
                if (direction != 0 && move(id, direction)) displacement -= direction * rowStep
            }
            delay(16)
        }
    }
    LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Source order", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                if (onDone != null) IconButton(onClick = onDone) { Icon(Icons.Rounded.Check, "Finish reordering sources") }
            }
            Text("Hold and drag a handle to reorder Sources, Explore and recording offers.", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onReset) { Text("Reset to default") }
        }
        itemsIndexed(ordered, key = { _, source -> source.id }) { index, source ->
            Surface(Modifier.fillMaxWidth().height(64.dp).testTag("source-order-row-${source.id}").zIndex(if (dragged == source.id) 1f else 0f)
                .graphicsLayer { translationY = if (dragged == source.id) displacement else 0f }
                .semantics {
                    customActions = buildList {
                        if (index > 0) add(CustomAccessibilityAction("Move up") { move(source.id, -1) })
                        if (index < ordered.lastIndex) add(CustomAccessibilityAction("Move down") { move(source.id, 1) })
                    }
                }, shape = MaterialTheme.shapes.large, color = if (dragged == source.id) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface) {
                Row(Modifier.padding(start = 24.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SourceLogo(source.id, Modifier.testTag("source-order-logo-${source.id}"))
                    Text(source.name, Modifier.weight(1f).padding(start = 12.dp).testTag("source-order-label-${source.id}"), style = MaterialTheme.typography.bodyLarge)
                    var menuOpen by remember { mutableStateOf(false) }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Rounded.MoreVert, "Move ${source.name}") }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("Move up") }, enabled = index > 0,
                                onClick = { menuOpen = false; move(source.id, -1) })
                            DropdownMenuItem(text = { Text("Move down") }, enabled = index < ordered.lastIndex,
                                onClick = { menuOpen = false; move(source.id, 1) })
                        }
                    }
                    Box(Modifier.size(48.dp).semantics { contentDescription = "Drag to reorder ${source.name}" }
                        .pointerInput(source.id, rowStep) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragged = source.id; displacement = 0f },
                                onDragEnd = { dragged = null; displacement = 0f },
                                onDragCancel = { dragged = null; displacement = 0f },
                                onDrag = { change, amount ->
                                    change.consume()
                                    displacement += amount.y
                                    val direction = if (displacement > rowStep / 2) 1 else if (displacement < -rowStep / 2) -1 else 0
                                    if (direction != 0 && move(source.id, direction)) displacement -= direction * rowStep
                                },
                            )
                        }, contentAlignment = Alignment.Center) { Icon(Icons.Rounded.DragHandle, null) }
                }
            }
        }
    }
}
