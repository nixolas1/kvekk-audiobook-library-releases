@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.mybooks.ui

import android.content.Context
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.mybooks.data.Book
import app.mybooks.data.LibraryList
import app.mybooks.data.LibraryListMembership
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray

internal data class BookListShelf(val id: String, val name: String, val books: List<Book>)

internal fun bookshelfRows(
    books: List<Book>, lists: List<LibraryList>, memberships: List<LibraryListMembership>, selected: String?,
): List<BookListShelf> {
    val byBook = memberships.groupBy({ it.bookId }, { it.listId })
    val groups = mutableMapOf<String, MutableList<Book>>()
    for (book in books) {
        for (id in byBook[book.id] ?: listOf("default")) {
            if (selected == null || selected == id) groups.getOrPut(id) { mutableListOf() }.add(book)
        }
    }
    return (lists + LibraryList("default", "Default")).filter { selected == null || it.id == selected }
        .map { list -> BookListShelf(list.id, list.name, groups[list.id].orEmpty()) }
}

// A filter temporarily hides slots. Preserve them, including when the same book is on other shelves.
internal fun mergeShelfOrder(saved: List<String>, all: List<String>, visible: List<String>): List<String> {
    val positions = saved.withIndex().associate { it.value to it.index }
    val fullOrder = all.sortedBy { positions[it] ?: Int.MAX_VALUE }
    val ids = visible.toSet()
    val replacements = visible.iterator()
    return fullOrder.map { if (it in ids) replacements.next() else it }
}

internal class ShelfOrder(
    private val state: LazyListState, initial: List<String>, private val save: (List<String>) -> Unit,
) {
    var ids by mutableStateOf(initial)
        private set
    var dragging by mutableStateOf<String?>(null)
        private set
    private var displacement by mutableFloatStateOf(0f)
    private var start = initial

    fun applyOrder(next: List<String>) {
        if (next == ids) return
        state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        ids = next
        save(ids)
    }

    private fun move(id: String, direction: Int): Boolean {
        val from = ids.indexOf(id)
        val to = from + direction
        if (from < 0 || to !in ids.indices) return false
        // Keep the viewport fixed even when the first visible item's key moves.
        state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        ids = ids.toMutableList().apply { add(to, removeAt(from)) }
        return true
    }

    private fun advance(id: String, delta: Float) {
        displacement += delta
        val info = state.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.key == id } ?: return
        val step = item.size + info.mainAxisItemSpacing
        val direction = if (displacement > 0) 1 else -1
        while (step > 0 && displacement * direction > step / 2f && move(id, direction)) {
            displacement -= direction * step
        }
    }

    suspend fun scrollAtEdge(id: String) {
        while (dragging == id) {
            val layout = state.layoutInfo
            layout.visibleItemsInfo.firstOrNull { it.key == id }?.let { item ->
                val center = item.offset + item.size / 2 + displacement
                val edge = item.size * .45f
                val delta = when {
                    center < layout.viewportStartOffset + edge -> -12f
                    center > layout.viewportEndOffset - edge -> 12f
                    else -> 0f
                }
                if (delta != 0f) advance(id, state.scrollBy(delta))
            }
            delay(16)
        }
    }

    fun placement(id: String, vertical: Boolean): Modifier =
        Modifier.zIndex(if (dragging == id) 1f else 0f).graphicsLayer {
            val active = dragging == id
            translationY = if (active && vertical) displacement else 0f
            translationX = if (active && !vertical) displacement else 0f
            scaleX = if (active) 1.04f else 1f
            scaleY = scaleX
        }

    fun handle(id: String, vertical: Boolean): Modifier {
        if (ids.size < 2) return Modifier
        val actions = Modifier.semantics {
            fun shift(direction: Int): Boolean = move(id, direction).also { if (it) save(ids) }
            customActions = buildList {
                if (id != ids.first()) add(CustomAccessibilityAction(if (vertical) "Move up" else "Move left") { shift(-1) })
                if (id != ids.last()) add(CustomAccessibilityAction(if (vertical) "Move down" else "Move right") { shift(1) })
            }
        }
        if (!vertical) return actions // Cover gestures belong to the common viewport.
        return actions.pointerInput(this, id) {
            detectDragGestures(
                onDragStart = { start = ids; dragging = id; displacement = 0f },
                onDragCancel = { dragging = null; ids = start },
                onDragEnd = { dragging = null; if (ids != start) save(ids) },
                onDrag = { change, amount ->
                    change.consume()
                    advance(id, amount.y)
                },
            )
        }
    }
}

@Composable internal fun rememberShelfOrder(
    state: LazyListState, key: String, visible: List<String>, all: List<String>, editing: Boolean, revision: Int = 0,
): ShelfOrder {
    val context = LocalContext.current
    val order = remember(state, key, visible, all, editing, revision) {
        val prefs = context.getSharedPreferences("bookshelf_order", Context.MODE_PRIVATE)
        val saved = prefs.shelfIds(key)
        val positions = saved.withIndex().associate { it.value to it.index }
        ShelfOrder(state, visible.sortedBy { positions[it] ?: Int.MAX_VALUE }) { current ->
            prefs.edit().putString(key, JSONArray(mergeShelfOrder(saved, all, current)).toString()).apply()
        }
    }
    LaunchedEffect(order, order.dragging) { order.dragging?.let { order.scrollAtEdge(it) } }
    return order
}

@Composable internal fun LazyItemScope.BookshelfRow(
    row: BookListShelf, all: BookListShelf, rows: ShelfOrder, drag: BookshelfDrag, editing: Boolean, onBook: (Book) -> Unit, onOptions: (Book) -> Unit,
) {
    val state = rememberLazyListState()
    val order = rememberShelfOrder(state, "books/${row.id}", row.books.map { it.id }, all.books.map { it.id }, editing, drag.revision)
    val target = remember(row, all, order) { ShelfTarget(row, all, order, state) }
    if (editing) DisposableEffect(target, drag) {
        drag.targets[row.id] = target
        onDispose { drag.targets.remove(row.id, target) }
    }
    val hovered = drag.drop?.takeIf { it.shelf === target }
    val lifted = drag.lifted
    val pending = drag.pending
    val slots = remember(order.ids, lifted, hovered, pending, row) {
        when {
            lifted != null -> previewShelfSlots(order.ids, lifted.book.id, lifted.source.row.id == row.id, hovered?.gap)
            pending != null && row == pending.from -> order.ids - pending.book.id
            pending != null && row.id == pending.to.id -> pending.ids
            else -> order.ids
        }
    }
    // Anchor the viewport in the same composition that installs the new item keys.
    // A request from the pointer event can be consumed by a measure of the old slots.
    if (editing) DisposableEffect(state, slots) {
        state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        onDispose {}
    }
    val byId = remember(row.books) { row.books.associateBy { it.id } }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val motion = if (editing) rememberInfiniteTransition(label = "Arrange books").animateFloat(
        -1.6f, 1.6f, infiniteRepeatable(tween(155, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Wiggle",
    ) else null
    Column(Modifier.fillMaxWidth().then(if (rows.dragging == row.id) Modifier else Modifier.animateItem())
        .then(rows.placement(row.id, true))
        .then(if (hovered != null) Modifier.semantics { stateDescription = "Move to ${row.name}" } else Modifier)
        .background(if (hovered != null) colors.primary.copy(alpha = .09f) else colors.background).padding(bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp).height(52.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(row.name, Modifier.weight(1f), fontFamily = FontFamily.Serif,
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (row.books.size == 1) "1 book" else "${row.books.size} books",
                Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            if (editing && rows.ids.size > 1) {
                Box(Modifier.size(48.dp).semantics { contentDescription = "Move ${row.name}" }.then(rows.handle(row.id, true)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.DragHandle, null, tint = colors.primary)
                }
            } else if (!editing && (state.canScrollBackward || state.canScrollForward)) {
                IconButton(enabled = state.canScrollBackward, onClick = {
                    scope.launch { state.animateScrollToItem((state.firstVisibleItemIndex - 1).coerceAtLeast(0)) }
                }) { Icon(Icons.Rounded.ChevronLeft, "Previous books in ${row.name}") }
                IconButton(enabled = state.canScrollForward, onClick = {
                    scope.launch { state.animateScrollToItem((state.firstVisibleItemIndex + 1).coerceAtMost(row.books.lastIndex)) }
                }) { Icon(Icons.Rounded.ChevronRight, "Next books in ${row.name}") }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().onGloballyPositioned { target.covers = it }) {
            // Round down in pixels so rounding three covers never creates a phantom scroll step.
            val width = with(androidx.compose.ui.platform.LocalDensity.current) {
                val available = constraints.maxWidth - 2 * (24.dp.roundToPx() + 12.dp.roundToPx())
                (available / 3).toDp().coerceIn(88.dp, 148.dp)
            }
            if (slots.isEmpty()) {
                Box(Modifier.fillMaxWidth().height(width * 1.38f + 6.dp)
                    .semantics { contentDescription = "Drop on ${row.name}" }, contentAlignment = Alignment.Center) {
                    Text("Drop a book here", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
            } else LazyRow(state = state, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                // A gap belongs to its slot, never follow it to the other end of a shelf.
                itemsIndexed(slots, key = { index, id -> id ?: index }) { index, id ->
                    if (id == null) {
                        Spacer(Modifier.width(width).height(width * 1.38f))
                        return@itemsIndexed
                    }
                    val book = byId[id] ?: pending?.book?.takeIf { it.id == id } ?: return@itemsIndexed
                    val action = if (editing) order.handle(id, false) else Modifier.combinedClickable(
                        onClick = { onBook(book) }, onLongClickLabel = "Book options", onLongClick = { onOptions(book) })
                    Box(Modifier.width(width).height(width * 1.38f)
                        .animateItem(fadeInSpec = null, placementSpec = tween(220, easing = FastOutSlowInEasing), fadeOutSpec = null)
                        .graphicsLayer {
                            rotationZ = (motion?.value ?: 0f) * if (index % 2 == 0) 1f else -1f
                        }
                        .semantics { contentDescription = book.title; stateDescription = libraryBookStatus(book) }
                        .then(action)) {
                        Cover(book.title, book.coverUrl, Modifier.fillMaxSize())
                        libraryProgress(book)?.let { BookProgressBar(it) }
                        LibraryCloudBadge(book, Modifier.align(Alignment.TopStart))
                    }
                }
            }
        }
        ShelfLedge()
    }
}

@Composable private fun ShelfLedge() {
    val colors = MaterialTheme.colorScheme
    Spacer(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(16.dp).drawWithCache {
        val depth = 6.dp.toPx()
        val inset = 6.dp.toPx()
        val radius = 2.dp.toPx()
        val width = size.width
        val top = Path().apply {
            moveTo(inset, 0f)
            lineTo(width - inset, 0f)
            lineTo(width - radius, depth - radius)
            quadraticTo(width, depth, width, depth + radius)
            lineTo(0f, depth + radius)
            quadraticTo(0f, depth, radius, depth - radius)
            close()
        }
        // Darken the back where the books meet the shelf, leaving a fine lit edge.
        val timber = colors.outlineVariant
        val plane = Brush.verticalGradient(
            listOf(lerp(timber, Color.Black, .38f), lerp(timber, colors.outline, .28f)), endY = depth,
        )
        val face = Brush.verticalGradient(
            listOf(lerp(timber, Color.Black, .13f), lerp(timber, Color.Black, .23f)), startY = depth,
        )
        val shadow = Brush.verticalGradient(
            listOf(Color.Black.copy(alpha = .18f), Color.Transparent), startY = size.height, endY = size.height + 8.dp.toPx(),
        )
        onDrawBehind {
            drawRect(shadow, Offset(inset, size.height), Size(width - 2 * inset, 8.dp.toPx()))
            drawPath(top, plane)
            drawRoundRect(face, Offset(0f, depth), Size(width, size.height - depth), CornerRadius(radius))
            drawLine(Color.White.copy(alpha = .12f), Offset(radius, depth), Offset(width - radius, depth), .65.dp.toPx())
        }
    })
}
