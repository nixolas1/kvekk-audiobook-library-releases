@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package app.mybooks.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import app.mybooks.data.CoverBackgroundRemoval
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

internal enum class CoverEditorTool { Keep, Remove, Preview }

/** The same Fit + zoom + pan mapping drives both pixels and interaction coordinates. */
internal data class CoverEditorViewport(val canvas: Size, val imageWidth: Int, val imageHeight: Int,
    val zoom: Float = 1f, val pan: Offset = Offset.Zero) {
    val scale: Float get() = min(canvas.width / imageWidth, canvas.height / imageHeight) * zoom
    val left: Float get() = (canvas.width - imageWidth * scale) / 2 + pan.x
    val top: Float get() = (canvas.height - imageHeight * scale) / 2 + pan.y
    fun point(position: Offset): CoverBackgroundRemoval.Point? {
        if (scale <= 0) return null
        val x = (position.x - left) / (imageWidth * scale)
        val y = (position.y - top) / (imageHeight * scale)
        return if (x in 0f..1f && y in 0f..1f) CoverBackgroundRemoval.Point(x, y) else null
    }
    fun clampedPan(candidate: Offset): Offset {
        val x = ((imageWidth * scale - canvas.width) / 2).coerceAtLeast(0f)
        val y = ((imageHeight * scale - canvas.height) / 2).coerceAtLeast(0f)
        return Offset(candidate.x.coerceIn(-x, x), candidate.y.coerceIn(-y, y))
    }
}

internal class CoverEditorSession(val original: Bitmap, initial: Bitmap, initialCanApply: Boolean = true) {
    var hasEdit by mutableStateOf(initialCanApply)
        private set
    var image by mutableStateOf(initial.copy(Bitmap.Config.ARGB_8888, true))
        private set
    var revision by mutableIntStateOf(0)
        private set
    var strokes by mutableStateOf<List<CoverBackgroundRemoval.Stroke>>(emptyList())
        private set
    private data class Snapshot(val image: Bitmap, val strokes: List<CoverBackgroundRemoval.Stroke>, val valid: Boolean)
    private val history = mutableStateListOf<Snapshot>()
    private var beforeRefinement by mutableStateOf<Snapshot?>(null)
    val canUndo get() = history.isNotEmpty()
    val canRevertRefinement get() = beforeRefinement != null
    private fun snapshot() = Snapshot(image.copy(Bitmap.Config.ARGB_8888, false), strokes, hasEdit)
    fun checkpoint(preserveRefinement: Boolean = false) {
        if (!preserveRefinement) beforeRefinement = null
        history.add(snapshot())
        while (history.size > 8) history.removeAt(0)
        revision++
    }
    fun replace(bitmap: Bitmap, refinement: Boolean = false) {
        if (refinement) beforeRefinement = snapshot() else beforeRefinement = null
        checkpoint(preserveRefinement = refinement)
        image = bitmap.copy(Bitmap.Config.ARGB_8888, true)
        hasEdit = true
        if (!refinement) strokes = emptyList()
        revision++
    }
    fun undo() {
        val previous = history.removeLastOrNull() ?: return
        image = previous.image.copy(Bitmap.Config.ARGB_8888, true); strokes = previous.strokes; hasEdit = previous.valid
        beforeRefinement = null; revision++
    }
    fun revertRefinement() {
        val previous = beforeRefinement ?: return
        checkpoint(); image = previous.image.copy(Bitmap.Config.ARGB_8888, true); strokes = previous.strokes; hasEdit = previous.valid
        beforeRefinement = null; revision++
    }
    fun finishStroke(stroke: CoverBackgroundRemoval.Stroke) { strokes = strokes + stroke; revision++ }
    private fun brushPaint(keep: Boolean, radius: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        strokeWidth = 2 * radius * min(original.width, original.height)
        if (keep) {
            shader = BitmapShader(original, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
        } else xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    fun paint(from: CoverBackgroundRemoval.Point, to: CoverBackgroundRemoval.Point, keep: Boolean, radius: Float) {
        val paint = brushPaint(keep, radius)
        val canvas = android.graphics.Canvas(image)
        if (from == to) canvas.drawPoint(from.x * original.width, from.y * original.height, paint)
        else canvas.drawLine(from.x * original.width, from.y * original.height, to.x * original.width, to.y * original.height, paint)
        hasEdit = true; revision++
    }
    /** One paint/shader/canvas per completed gesture, with no per-point history or list copies. */
    fun commitStroke(stroke: CoverBackgroundRemoval.Stroke) {
        val first = stroke.points.firstOrNull() ?: return
        checkpoint()
        val paint = brushPaint(stroke.brush == CoverBackgroundRemoval.Brush.Keep, stroke.radius)
        val canvas = android.graphics.Canvas(image)
        canvas.drawPoint(first.x * original.width, first.y * original.height, paint)
        for (index in 1 until stroke.points.size) {
            val from = stroke.points[index - 1]; val to = stroke.points[index]
            canvas.drawLine(from.x * original.width, from.y * original.height, to.x * original.width, to.y * original.height, paint)
        }
        hasEdit = true
        finishStroke(stroke)
    }
}

@Composable
internal fun PlayerCoverCutoutDialog(bookId: String, source: String, store: PlayerCoverCutouts,
    onApplied: (String) -> Unit, onDismiss: () -> Unit, initialPath: String? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var overflow by remember { mutableStateOf(false) }
    var brushOptions by remember { mutableStateOf(false) }
    var draftStroke by remember { mutableStateOf<CoverBackgroundRemoval.Stroke?>(null) }
    var session by remember(bookId, source) { mutableStateOf<CoverEditorSession?>(null) }
    var tool by remember { mutableStateOf(CoverEditorTool.Keep) }
    var error by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var loadAttempt by remember { mutableIntStateOf(0) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var canvasSize by remember { mutableStateOf(Size.Zero) }
    var brushRadius by remember { mutableFloatStateOf(.025f) }
    LaunchedEffect(bookId, source, loadAttempt) {
        working = "Opening cover…"; error = null
        try {
            val result = context.imageLoader.execute(ImageRequest.Builder(context).data(source).allowHardware(false).size(1024).build())
            check(result is SuccessResult) { "Original cover unavailable" }
            val original = result.drawable.toBitmap().copy(Bitmap.Config.ARGB_8888, false)
            val initial = if (initialPath != null) {
                val saved = context.imageLoader.execute(ImageRequest.Builder(context).data(initialPath).allowHardware(false).build())
                if (saved is SuccessResult) saved.drawable.toBitmap() else null
            } else null
            val flat = if (initial == null) withContext(Dispatchers.Default) { CoverBackgroundRemoval.flatPreview(original) } else null
            val chosen = initial?.let { if (it.width == original.width && it.height == original.height) it else Bitmap.createScaledBitmap(it, original.width, original.height, true) }
            session = CoverEditorSession(original, chosen ?: flat ?: original, initialCanApply = chosen != null || flat != null)
            tool = if (chosen != null || flat != null) CoverEditorTool.Preview else CoverEditorTool.Keep
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = "Could not open the original cover. Check that it is available, or choose another cover." }
        finally { working = null }
    }
    fun centerStroke(keep: Boolean, point: CoverBackgroundRemoval.Point = CoverBackgroundRemoval.Point(.5f, .5f)) {
        val current = session ?: return
        if (working != null) return
        current.checkpoint(); current.paint(point, point, keep, brushRadius)
        current.finishStroke(CoverBackgroundRemoval.Stroke(if (keep) CoverBackgroundRemoval.Brush.Keep else CoverBackgroundRemoval.Brush.Remove, listOf(point), brushRadius))
    }
    fun save() {
        val current = session ?: return
        if (!current.hasEdit || working != null || saving) return
        saving = true; error = null
        scope.launch {
            try { onApplied(store.apply(bookId, source, current.image)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = "Could not save artwork. Check available storage and try again." }
            finally { saving = false }
        }
    }
    fun refine() {
        val current = session ?: return
        working = "Refining edges…"; error = null
        val input = current.image.copy(Bitmap.Config.ARGB_8888, false)
        val strokes = current.strokes
        scope.launch {
            try { current.replace(CoverBackgroundRemoval.refine(current.original, input, strokes), refinement = true); tool = CoverEditorTool.Preview }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: CoverBackgroundRemoval.Failure) { error = failure.userMessage + " Your edit is unchanged." }
            catch (_: Exception) { error = "Could not refine these edges. Your edit is unchanged." }
            finally { working = null }
        }
    }
    val touchUp = tool == CoverEditorTool.Keep || tool == CoverEditorTool.Remove
    val enabled = working == null && !saving
    Dialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().systemBarsPadding(), color = MaterialTheme.colorScheme.surface) {
            Scaffold(containerColor = MaterialTheme.colorScheme.surface, topBar = {
                TopAppBar(title = { Text("Cover") }, navigationIcon = {
                    IconButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.size(48.dp).testTag("cutout_cancel")) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel")
                    }
                }, actions = {
                    if (session?.canUndo == true) IconButton(onClick = { session?.undo(); error = null }, enabled = enabled,
                        modifier = Modifier.size(48.dp).testTag("cutout_undo")) { Icon(Icons.Rounded.Undo, contentDescription = "Undo") }
                    TextButton(onClick = ::save, enabled = session?.hasEdit == true && enabled,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("cutout_apply")) { Text(if (saving) "Saving…" else "Save") }
                    Box {
                        IconButton(onClick = { overflow = true }, enabled = session != null && enabled,
                            modifier = Modifier.size(48.dp).testTag("cutout_overflow")) { Icon(Icons.Rounded.MoreVert, contentDescription = "More cover options") }
                        DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                            if (touchUp) DropdownMenuItem(text = { Text("Start empty") }, onClick = {
                                overflow = false
                                session?.let { it.replace(Bitmap.createBitmap(it.original.width, it.original.height, Bitmap.Config.ARGB_8888)) }
                                tool = CoverEditorTool.Keep; error = null
                            }, modifier = Modifier.testTag("cutout_start_empty"))
                            if (session?.canRevertRefinement == true) DropdownMenuItem(text = { Text("Revert refinement") },
                                onClick = { overflow = false; session?.revertRefinement() }, modifier = Modifier.testTag("cutout_revert_refinement"))
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Zoom in") }, enabled = zoom < 5f, onClick = { overflow = false; zoom = (zoom + .5f).coerceAtMost(5f) }, modifier = Modifier.testTag("cutout_zoom_in"))
                            DropdownMenuItem(text = { Text("Zoom out") }, enabled = zoom > 1f, onClick = {
                                overflow = false; zoom = (zoom - .5f).coerceAtLeast(1f)
                                session?.let { pan = CoverEditorViewport(canvasSize, it.original.width, it.original.height, zoom, pan).clampedPan(pan) }
                            }, modifier = Modifier.testTag("cutout_zoom_out"))
                            if (zoom > 1f) listOf("left" to Offset(64f,0f), "right" to Offset(-64f,0f), "up" to Offset(0f,64f), "down" to Offset(0f,-64f)).forEach { (direction, movement) ->
                                DropdownMenuItem(text = { Text("Move $direction") }, onClick = {
                                    overflow = false
                                    session?.let { pan = CoverEditorViewport(canvasSize, it.original.width, it.original.height, zoom, pan).clampedPan(pan + movement) }
                                }, modifier = Modifier.testTag("cutout_pan_$direction"))
                            }
                            DropdownMenuItem(text = { Text("Reset view") }, onClick = { overflow = false; zoom = 1f; pan = Offset.Zero }, modifier = Modifier.testTag("cutout_zoom_reset"))
                        }
                    }
                })
            }) { insets ->
                Column(Modifier.fillMaxSize().padding(insets)) {
                    if (touchUp && working == null) Text("Mark Keep and Remove, then refine edges", modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    val current = session
                    if (current != null) {
                        val keepColor = MaterialTheme.colorScheme.primary
                        val removeColor = MaterialTheme.colorScheme.error
                        val viewport = CoverEditorViewport(canvasSize, current.original.width, current.original.height, zoom, pan)
                        val latestViewport by rememberUpdatedState(viewport)
                        val revision = current.revision
                        val originalImage = remember(current) { current.original.asImageBitmap() }
                        val editedImage = remember(current, revision) { current.image.asImageBitmap() }
                        Canvas(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(MaterialTheme.colorScheme.surface)
                            .onSizeChanged { canvasSize = Size(it.width.toFloat(), it.height.toFloat()) }
                            .testTag("cutout_editor_canvas")
                            .semantics {
                                contentDescription = "Cover editor"
                                stateDescription = "${tool.name} mode, ${(zoom * 100).toInt()} percent zoom"
                                val centerPoint = viewport.point(Offset(canvasSize.width / 2, canvasSize.height / 2)) ?: CoverBackgroundRemoval.Point(.5f,.5f)
                                customActions = listOf(
                                    CustomAccessibilityAction("Keep center") { centerStroke(true, centerPoint); true },
                                    CustomAccessibilityAction("Remove center") { centerStroke(false, centerPoint); true })
                            }
                            .pointerInput(tool, working, saving, brushRadius, current) {
                                if (working != null || saving) return@pointerInput
                                try {
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        val points = mutableListOf<CoverBackgroundRemoval.Point>()
                                        val keep = tool == CoverEditorTool.Keep
                                        val painting = tool == CoverEditorTool.Keep || tool == CoverEditorTool.Remove
                                        var transformed = false
                                        latestViewport.point(down.position)?.let { if (painting) points += it }
                                        if (painting && points.isNotEmpty()) draftStroke = CoverBackgroundRemoval.Stroke(if (keep) CoverBackgroundRemoval.Brush.Keep else CoverBackgroundRemoval.Brush.Remove, points.toList(), brushRadius)
                                        down.consume()
                                        do {
                                            val event = awaitPointerEvent()
                                            val pressed = event.changes.count { it.pressed }
                                            if (event.changes.any { it.id != down.id } || transformed) {
                                                transformed = true; draftStroke = null; points.clear()
                                                val view = latestViewport
                                                val centroid = event.calculateCentroid(useCurrent = false)
                                                if (centroid != Offset.Unspecified) {
                                                    val nextZoom = (view.zoom * if (pressed >= 2) event.calculateZoom() else 1f).coerceIn(1f,5f)
                                                    val ratio = nextZoom / view.zoom
                                                    val center = Offset(view.canvas.width / 2, view.canvas.height / 2)
                                                    val nextPan = (view.pan - (centroid - center)) * ratio + (centroid - center) + event.calculatePan()
                                                    zoom = nextZoom; pan = view.copy(zoom = nextZoom).clampedPan(nextPan)
                                                }
                                            } else {
                                                val pointer = event.changes.firstOrNull { it.id == down.id }
                                                if (pointer != null) {
                                                    if (painting) latestViewport.point(pointer.position)?.let { points += it }
                                                    if (painting && points.isNotEmpty()) draftStroke = CoverBackgroundRemoval.Stroke(if (keep) CoverBackgroundRemoval.Brush.Keep else CoverBackgroundRemoval.Brush.Remove, points.toList(), brushRadius)
                                                }
                                            }
                                            event.changes.forEach { it.consume() }
                                        } while (event.changes.any { it.pressed })
                                        if (!transformed) {
                                            if (painting && points.isNotEmpty()) {
                                                current.commitStroke(CoverBackgroundRemoval.Stroke(if (keep) CoverBackgroundRemoval.Brush.Keep else CoverBackgroundRemoval.Brush.Remove, points.toList(), brushRadius))
                                            }
                                        }
                                        draftStroke = null
                                    }
                                } finally { draftStroke = null }
                            }) {
                            withTransform({ translate(viewport.left, viewport.top); scale(viewport.scale,viewport.scale,Offset.Zero) }) {
                                if (touchUp) drawImage(originalImage, alpha = .22f)
                                drawImage(editedImage)
                                if (touchUp) (current.strokes + listOfNotNull(draftStroke)).forEach { stroke ->
                                    val points = stroke.points
                                    if (points.isNotEmpty()) {
                                        val color = if (stroke.brush == CoverBackgroundRemoval.Brush.Keep) keepColor else removeColor
                                        val width = 2 * stroke.radius * min(current.original.width,current.original.height)
                                        if (points.all { it == points[0] }) drawCircle(color.copy(alpha=.65f),width/2,Offset(points[0].x*current.original.width,points[0].y*current.original.height))
                                        else {
                                            val path = Path().apply { moveTo(points[0].x*current.original.width,points[0].y*current.original.height); points.drop(1).forEach { lineTo(it.x*current.original.width,it.y*current.original.height) } }
                                            drawPath(path,color.copy(alpha=.65f),style=Stroke(width,cap=StrokeCap.Round))
                                        }
                                    }
                                }
                            }
                        }
                    } else Spacer(Modifier.weight(1f))
                    Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (touchUp && current != null) {
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                listOf(CoverEditorTool.Keep,CoverEditorTool.Remove).forEachIndexed { index, choice ->
                                    SegmentedButton(selected = tool == choice, onClick = { tool = choice }, enabled = enabled,
                                        shape = SegmentedButtonDefaults.itemShape(index,2), modifier = Modifier.heightIn(min=48.dp).testTag("cutout_tool_${choice.name.lowercase()}")) { Text(choice.name) }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                Box {
                                    IconButton(onClick = { brushOptions = true }, enabled = enabled, modifier = Modifier.size(48.dp).testTag("cutout_brush_size")) { Icon(Icons.Rounded.Tune,contentDescription="Brush size") }
                                    DropdownMenu(expanded = brushOptions,onDismissRequest={brushOptions=false}) {
                                        Column(Modifier.width(240.dp).padding(16.dp)) {
                                            Text("Brush size",style=MaterialTheme.typography.labelLarge)
                                            Slider(value=brushRadius,onValueChange={brushRadius=it},valueRange=.005f.. .08f,enabled=enabled)
                                        }
                                    }
                                }
                                TextButton(onClick=::refine,enabled=current.strokes.isNotEmpty() && enabled,modifier=Modifier.heightIn(min=48.dp).testTag("cutout_refine")) { Text("Refine edges") }
                                TextButton(onClick={tool=CoverEditorTool.Preview},enabled=enabled,modifier=Modifier.heightIn(min=48.dp).testTag("cutout_touch_up_done")) { Icon(Icons.Rounded.Check,null,Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Done") }
                            }
                        } else if (current != null) TextButton(onClick={tool=CoverEditorTool.Keep;error=null},enabled=enabled,
                            modifier=Modifier.heightIn(min=48.dp).testTag("cutout_touch_up")) { Text("Touch up") }
                        working?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(it,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(top=8.dp)) }
                        error?.let { Text(it,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error) }
                        if (session == null && error != null) TextButton(onClick={loadAttempt++}) { Text("Try opening cover again") }
                    }
                }
            }
        }
    }
}
