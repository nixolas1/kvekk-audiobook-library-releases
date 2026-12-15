package app.mybooks.ui

import android.content.SharedPreferences
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import app.mybooks.data.Book
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray

internal fun SharedPreferences.shelfIds(key: String): List<String> =
    JSONArray(getString(key, "[]") ?: "[]").let { array -> List(array.length()) { array.getString(it) } }

// The insertion index is a gap in the original sequence, including when the destination
// already contains this book. Keep exactly one copy and preserve other books' relative order.
internal fun insertShelfBook(ids: List<String>, id: String, gap: Int): List<String> {
    val before = ids.take(gap).count { it != id }
    return ids.filterNot { it == id }.toMutableList().apply { add(before, id) }
}

internal class ShelfTarget(val row: BookListShelf, val all: BookListShelf, val order: ShelfOrder, val state: LazyListState) {
    var covers: LayoutCoordinates? = null
}

internal data class LiftedBook(val book: Book, val source: ShelfTarget, val bounds: Rect, val down: Offset)
internal data class ShelfDrop(val shelf: ShelfTarget, val gap: Int)
internal data class PendingDrop(val book: Book, val from: BookListShelf, val to: BookListShelf, val ids: List<String>) {
    // A move into an overlapping list may leave the destination unchanged. Check the
    // entire source shelf even if it has scrolled out of composition or disappeared.
    fun awaitingProjection(allRows: List<BookListShelf>, visibleRows: List<BookListShelf>): Boolean =
        allRows.any { row -> row.id == from.id && row.books.any { it.id == book.id } } &&
            visibleRows.any { it == to }
}

// null is a real, cover-sized space. The lifted book is rendered only in the viewport overlay.
// Retain a trailing slot on the source while hovering elsewhere so even a scrolled last page
// stays anchored and the original scroll position can be restored on cancellation.
internal fun previewShelfSlots(ids: List<String>, lifted: String, source: Boolean, gap: Int?): List<String?> =
    when {
        gap != null -> insertShelfBook(ids, lifted, gap).map { if (it == lifted) null else it }
        source -> (ids - lifted) + listOf(null)
        else -> ids
    }

/** The viewport owns the pointer, so recycling the original shelf cannot terminate the gesture. */
internal class BookshelfDrag(
    val list: LazyListState,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val onMove: suspend (String, String, String) -> Unit,
) {
    private var viewport: LayoutCoordinates? = null
    val targets = mutableMapOf<String, ShelfTarget>()
    val messages = SnackbarHostState()
    var lifted by mutableStateOf<LiftedBook?>(null)
        private set
    var pointer by mutableStateOf(Offset.Zero)
        private set
    var drop by mutableStateOf<ShelfDrop?>(null)
        private set
    var pending by mutableStateOf<PendingDrop?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var revision by mutableIntStateOf(0)
        private set
    var multiple: Set<String> = emptySet()

    private fun at(point: Offset): ShelfTarget? {
        val info = list.layoutInfo
        if (point.x !in 0f..info.viewportSize.width.toFloat() || point.y !in 0f..info.viewportSize.height.toFloat()) return null
        val item = info.visibleItemsInfo.firstOrNull { point.y >= it.offset && point.y < it.offset + it.size }
        return targets[item?.key as? String ?: return null]
    }

    private fun hit(point: Offset): LiftedBook? {
        val target = at(point) ?: return null
        val root = viewport?.takeIf { it.isAttached } ?: return null
        val covers = target.covers?.takeIf { it.isAttached } ?: return null
        val rect = root.localBoundingBoxOf(covers, clipBounds = false)
        val info = target.state.layoutInfo
        if (point.y !in rect.top..rect.bottom) return null
        val x = point.x - info.beforeContentPadding
        val item = info.visibleItemsInfo.firstOrNull { x >= it.offset && x < it.offset + it.size } ?: return null
        val book = target.row.books.firstOrNull { it.id == item.key } ?: return null
        val left = (item.offset + info.beforeContentPadding).toFloat()
        return LiftedBook(book, target, Rect(left, rect.bottom - item.size * 1.38f, left + item.size, rect.bottom), point)
    }

    private fun update(point: Offset) {
        pointer = point
        val next = at(point)?.let { target ->
            // Hit-test the unmodified slots. Animated covers and the extra target gap
            // must never feed their transient positions back into the insertion index.
            val state = target.state
            val layout = state.layoutInfo
            val width = layout.visibleItemsInfo.firstOrNull()?.size ?: return@let ShelfDrop(target, 0)
            val step = width + layout.mainAxisItemSpacing
            val x = point.x - layout.beforeContentPadding + state.firstVisibleItemScrollOffset
            val count = target.order.ids.size
            val origin = lifted
            val gap = if (origin != null && target.row.id == origin.source.row.id) {
                // Shift the neighbor once the lifted cover crosses halfway into its slot.
                val index = state.firstVisibleItemIndex + kotlin.math.floor((x + layout.mainAxisItemSpacing / 2f) / step).toInt()
                if (index > target.order.ids.indexOf(origin.book.id)) index + 1 else index
            } else {
                state.firstVisibleItemIndex + kotlin.math.ceil((x - width / 2f - 1f) / step).toInt()
            }
            ShelfDrop(target, gap.coerceIn(0, count))
        }
        drop = next
    }

    fun gestures() = Modifier.onGloballyPositioned { viewport = it }.pointerInput(this) {
        try {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                if (saving) return@awaitEachGesture
                val origin = hit(down.position) ?: return@awaitEachGesture
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull()?.takeIf { it.id == down.id && !it.isConsumed } ?: break
                    if (lifted == null && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        lifted = origin
                    }
                    if (lifted != null) {
                        change.consume()
                        update(change.position)
                    }
                    if (!change.pressed) {
                        drop?.let { finish(origin, it) }
                        break
                    }
                }
                cancel()
            }
        } finally { cancel() }
    }

    private fun cancel() {
        lifted = null
        drop = null
    }

    suspend fun scrollEdges(edge: Float) {
        fun velocity(at: Float, min: Float, max: Float) = when {
            at < min + edge -> -((min + edge - at) / edge).coerceIn(0f, 1f)
            at > max - edge -> ((at - max + edge) / edge).coerceIn(0f, 1f)
            else -> 0f
        } * edge * .17f
        while (lifted != null) {
            val info = list.layoutInfo
            val top = info.visibleItemsInfo.firstOrNull { it.key == "library-controls" }?.size ?: 0
            val y = velocity(pointer.y, top.toFloat(), info.viewportSize.height.toFloat())
            if (y != 0f) list.scrollBy(y)
            val x = velocity(pointer.x, 0f, info.viewportSize.width.toFloat())
            if (x != 0f && y == 0f) drop?.shelf?.state?.scrollBy(x)
            if (lifted != null) update(pointer)
            delay(16)
        }
    }

    fun clearPending() { pending = null }

    private fun finish(origin: LiftedBook, destination: ShelfDrop) {
        val source = origin.source
        val target = destination.shelf
        val id = origin.book.id
        val visible = insertShelfBook(target.order.ids, id, destination.gap)
        if (source.row.id == target.row.id) {
            target.order.applyOrder(visible)
            return
        }
        if (target.row.id == "default" && id in multiple) {
            scope.launch { messages.showSnackbar("This book is in other lists. Use Manage lists to move it to Default.") }
            return
        }
        pending = PendingDrop(origin.book, source.row, target.row, visible)
        saving = true
        scope.launch {
            try {
                onMove(id, source.row.id, target.row.id)
                val fromKey = "books/${source.row.id}"
                val toKey = "books/${target.row.id}"
                val all = (target.all.books.map { it.id } + id).distinct()
                val ordered = mergeShelfOrder(prefs.shelfIds(toKey), all, visible)
                prefs.edit().putString(fromKey, JSONArray(prefs.shelfIds(fromKey) - id).toString())
                    .putString(toKey, JSONArray(ordered).toString()).apply()
                revision++
            } catch (ex: CancellationException) {
                pending = null
                throw ex
            } catch (_: Exception) {
                pending = null
                scope.launch { messages.showSnackbar("Couldn’t move book. Try again.") }
            } finally { saving = false }
        }
    }
}

@Composable internal fun BoxScope.BookshelfOverlay(drag: BookshelfDrag) {
    val density = LocalDensity.current
    val lifted = drag.lifted
    LaunchedEffect(lifted) {
        if (lifted != null) drag.scrollEdges(with(density) { 48.dp.toPx() })
    }
    if (lifted != null) {
        val bounds = lifted.bounds
        Cover(lifted.book.title, lifted.book.coverUrl, Modifier
            .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
            .graphicsLayer {
                val position = bounds.topLeft + (drag.pointer - lifted.down)
                translationX = position.x
                translationY = position.y
                scaleX = 1.04f
                scaleY = 1.04f
                alpha = .86f
            }.shadow(12.dp, RoundedCornerShape(6.dp)).clearAndSetSemantics {})
    }
    SnackbarHost(drag.messages, Modifier.align(Alignment.BottomCenter))
}
