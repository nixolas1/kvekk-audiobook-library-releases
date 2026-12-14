@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.mybooks.ui

import android.graphics.drawable.ColorDrawable
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mybooks.companion.*
import app.mybooks.data.Book
import java.io.File
import java.util.Locale

@Composable
internal fun CompanionViewer(
    repository: CompanionRepository,
    book: Book,
    audioChapterTitles: List<String>,
    currentChapterTitle: String,
    currentChapterIndex: Int = audioChapterTitles.indexOf(currentChapterTitle),
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { CompanionStore(File(context.applicationContext.filesDir, "companion")) }
    val states by repository.states.collectAsStateWithLifecycle()
    val state = states[book.id] ?: CompanionState.Idle
    val screen = LocalConfiguration.current
    val horizontalPadding = if (screen.screenWidthDp < 360) 16.dp else 24.dp

    var activeImage by remember(book.id) { mutableStateOf<EpubIllustration?>(null) }
    var overviewOpen by rememberSaveable(book.id) { mutableStateOf(false) }

    LaunchedEffect(book.id, repository, audioChapterTitles) {
        repository.request(book.id, book.title, book.author, audioChapterTitles)
    }

    fun retryOpen() = repository.request(book.id, book.title, book.author, audioChapterTitles)

    fun tryCandidate(candidate: CompanionCandidate) {
        activeImage = null
        overviewOpen = false
        repository.request(book.id, book.title, book.author, audioChapterTitles, candidate)
    }

    Dialog(
        onDismissRequest = {
            when {
                activeImage != null -> activeImage = null
                overviewOpen -> overviewOpen = false
                else -> onDismiss()
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        CompanionDialogSystemBars()
        BackHandler(enabled = activeImage != null) { activeImage = null }
        val colors = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.fillMaxSize().testTag("companion-viewer"),
            color = colors.background,
            contentColor = colors.onBackground,
        ) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                when (val current = state) {
                    is CompanionState.Ready -> CompanionReadyScreen(
                        model = current.model,
                        book = book,
                        store = store,
                        currentChapterIndex = currentChapterIndex,
                        horizontalPadding = horizontalPadding,
                        activeImage = activeImage,
                        onActiveImageChange = { activeImage = it },
                        overviewOpen = overviewOpen,
                        onOverviewOpenChange = { overviewOpen = it },
                        onTryCandidate = ::tryCandidate,
                        onClose = onDismiss,
                    )
                    else -> Column(Modifier.fillMaxSize()) {
                        CompanionHeaderRow(
                            bookTitle = book.title,
                            subtitle = nonReadySubtitle(current),
                            horizontalPadding = horizontalPadding,
                            onClose = onDismiss,
                        )
                        CompanionNonReadyBody(
                            state = current,
                            bookTitle = book.title,
                            horizontalPadding = horizontalPadding,
                            onRetry = ::retryOpen,
                            onClose = onDismiss,
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompanionReadyScreen(
    model: CompanionModel,
    book: Book,
    store: CompanionStore,
    currentChapterIndex: Int,
    horizontalPadding: Dp,
    activeImage: EpubIllustration?,
    onActiveImageChange: (EpubIllustration?) -> Unit,
    overviewOpen: Boolean,
    onOverviewOpenChange: (Boolean) -> Unit,
    onTryCandidate: (CompanionCandidate) -> Unit,
    onClose: () -> Unit,
) {
    val epub = model.epub
    val docCount = epub.documents.size
    val maxDocIndex = (docCount - 1).coerceAtLeast(0)
    val myMatch = remember(model, currentChapterIndex) { findAudioChapterMatch(model, currentChapterIndex) }
    val myDoc = (myMatch?.docIndex ?: 0).coerceIn(0, maxDocIndex)
    var followListening by rememberSaveable(book.id) { mutableStateOf(true) }
    var currentDoc by rememberSaveable(book.id, model.candidate.md5) { mutableIntStateOf(myDoc) }
    var currentFragment by rememberSaveable(book.id, model.candidate.md5) { mutableStateOf(myMatch?.toc?.fragment) }
    var scrollSequence by remember(book.id, model.candidate.md5) { mutableIntStateOf(0) }
    var scrollTarget by remember(book.id, model.candidate.md5) {
        mutableStateOf<CompanionScrollTarget?>(CompanionScrollTarget(myDoc, fragment = currentFragment, token = 0))
    }
    fun navigate(doc: Int, fragment: String?) {
        currentDoc = doc.coerceIn(0, maxDocIndex)
        currentFragment = fragment
        scrollSequence++
        scrollTarget = CompanionScrollTarget(currentDoc, fragment = fragment, token = scrollSequence)
    }
    LaunchedEffect(currentChapterIndex, followListening, model) {
        if (followListening) myMatch?.let { navigate(it.docIndex, it.toc?.fragment) }
    }

    val epubFile = remember(model.bookId, model.epubGeneration, model.candidate.md5) { store.epubFile(model) }
    val archive = remember(epubFile, model.epubGeneration, model.candidate.md5) {
        epubFile?.let { runCatching { CompanionZipArchive(it) }.getOrNull() }
    }
    DisposableEffect(archive) {
        onDispose { archive?.close() }
    }
    val imageLoader = remember(archive, epub.opfDir) {
        archive?.let { CompanionImageLoader(it, epub.opfDir) }
    }

    val nonDecoration = remember(epub) {
        epub.illustrations.filter { it.kind != IllustrationKind.DECORATION }
    }
    val frontIllustrations = remember(epub, nonDecoration) {
        nonDecoration.filter { epub.documents.getOrNull(it.docIndex)?.frontMatter == true }
    }
    val backIllustrations = remember(epub, nonDecoration) {
        nonDecoration.filter { epub.documents.getOrNull(it.docIndex)?.backMatter == true }
    }
    val nearby = remember(epub, currentDoc) {
        CompanionProximity.nearby(epub, currentDoc).take(12)
    }
    val hereCount = remember(nonDecoration, currentDoc) {
        nonDecoration.count { it.docIndex == currentDoc }
    }
    val nearbyOtherCount = remember(nearby, currentDoc) {
        nearby.count { it.docIndex != currentDoc }
    }

    val activeMatchForDoc = remember(model, myMatch, currentDoc) {
        myMatch?.takeIf { it.docIndex == currentDoc } ?: model.chapters.firstOrNull { it.docIndex == currentDoc }
    }
    val currentChapterLabel = remember(epub, currentDoc, currentFragment, activeMatchForDoc) {
        epub.toc.firstOrNull { it.href == epub.documents.getOrNull(currentDoc)?.href && it.fragment == currentFragment }
            ?.label?.takeIf { it.isNotBlank() } ?: companionDocumentLabel(epub, currentDoc, activeMatchForDoc)
    }
    val subtitle = remember(currentChapterLabel, hereCount, nearbyOtherCount) {
        val hereWord = if (hereCount == 1) "1 illustration" else "$hereCount illustrations"
        "$currentChapterLabel · $hereWord here · $nearbyOtherCount nearby"
    }

    val chapterTargets = remember(epub) { buildChapterNavTargets(epub) }
    val currentTargetIndex = chapterTargets.indexOfFirst { it.docIndex == currentDoc && it.fragment == currentFragment }
        .takeIf { it >= 0 } ?: chapterTargets.indexOfFirst { it.docIndex >= currentDoc }.coerceAtLeast(0)
    val prevDoc = chapterTargets.getOrNull(currentTargetIndex - 1)
    val nextDoc = chapterTargets.getOrNull(currentTargetIndex + 1)
    val upgradeCandidate = remember(model) { findUpgradeCandidate(model) }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            CompanionHeaderRow(
                bookTitle = book.title,
                subtitle = subtitle,
                horizontalPadding = horizontalPadding,
                onClose = onClose,
            )

            if (!epub.illustrated) {
                CompanionTextEditionNotice(
                    upgradeCandidate = upgradeCandidate,
                    horizontalPadding = horizontalPadding,
                    onTryCandidate = onTryCandidate,
                )
            }

            if (frontIllustrations.isNotEmpty() || nearby.isNotEmpty() || backIllustrations.isNotEmpty()) {
                CompanionNearbyStrip(
                    epub = epub,
                    currentDoc = currentDoc,
                    frontIllustrations = frontIllustrations,
                    nearby = nearby,
                    backIllustrations = backIllustrations,
                    imageLoader = imageLoader,
                    horizontalPadding = horizontalPadding,
                    onOpenIllustration = { onActiveImageChange(it) },
                )
            }

            CompanionChapterBar(
                chapterLabel = currentChapterLabel,
                canPrevious = prevDoc != null,
                canNext = nextDoc != null,
                canJumpToMyChapter = currentDoc != myDoc || currentFragment != myMatch?.toc?.fragment,
                followListening = followListening,
                horizontalPadding = horizontalPadding,
                onPrevious = {
                    prevDoc?.let {
                        navigate(it.docIndex, it.fragment)
                    }
                },
                onNext = {
                    nextDoc?.let {
                        navigate(it.docIndex, it.fragment)
                    }
                },
                onJumpToMyChapter = {
                    navigate(myDoc, myMatch?.toc?.fragment)
                },
                onOpenOverview = { onOverviewOpenChange(true) },
                onToggleFollow = {
                    followListening = !followListening
                    if (followListening && docCount > 0) {
                        findAudioChapterMatch(model, currentChapterIndex)?.let { match ->
                            navigate(match.docIndex, match.toc?.fragment)
                        }
                    }
                },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            Box(Modifier.weight(1f).fillMaxWidth().testTag("companion-page")) {
                if (archive != null && docCount > 0) {
                    CompanionEpubWebView(
                        archive = archive,
                        epub = epub,
                        docIndex = currentDoc,
                        horizontalInsetDp = horizontalPadding.value.toInt(),
                        scrollTarget = scrollTarget,
                        onOpenIllustration = { sourceDoc, order ->
                            epub.illustrations.firstOrNull {
                                it.docIndex == sourceDoc && it.orderInDoc == order
                            }?.let(onActiveImageChange)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        val selectedImage = activeImage
        if (selectedImage != null) {
            // The analyzer records each occurrence in spine and document order. Decorations
            // stay out of the gallery unless the reader explicitly opened one in the chapter.
            val pages = remember(epub, selectedImage) {
                if (selectedImage.kind != IllustrationKind.DECORATION) nonDecoration
                else epub.illustrations.filter { it.kind != IllustrationKind.DECORATION || it == selectedImage }
            }
            val pager = rememberPagerState(initialPage = pages.indexOf(selectedImage).coerceAtLeast(0)) { pages.size }
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("companion-image"),
            ) { index ->
                val illustration = pages[index]
                CompanionImageView(
                    modifier = if (index == pager.currentPage) Modifier else Modifier.clearAndSetSemantics {},
                    illustration = illustration,
                    epub = epub,
                    archive = archive,
                    imageLoader = imageLoader,
                    horizontalPadding = horizontalPadding,
                    onShowInChapter = {
                        scrollSequence++
                        if (currentDoc != illustration.docIndex) currentFragment = null
                        currentDoc = illustration.docIndex.coerceIn(0, maxDocIndex)
                        scrollTarget = CompanionScrollTarget(
                            docIndex = currentDoc,
                            orderInDoc = illustration.orderInDoc,
                            token = scrollSequence,
                        )
                        onActiveImageChange(null)
                    },
                    onClose = { onActiveImageChange(null) },
                )
            }
        }

    }

    if (overviewOpen) {
        CompanionOverviewSheet(
            epub = epub,
            nonDecoration = nonDecoration,
            imageLoader = imageLoader,
            upgradeCandidate = upgradeCandidate,
            onSelectIllustration = { illustration ->
                onOverviewOpenChange(false)
                onActiveImageChange(illustration)
            },
            onTryCandidate = onTryCandidate,
            onDismiss = { onOverviewOpenChange(false) },
        )
    }
}

@Composable
private fun CompanionHeaderRow(
    bookTitle: String,
    subtitle: String,
    horizontalPadding: Dp,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val trailingInset = (horizontalPadding - 12.dp).coerceAtLeast(4.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = horizontalPadding, end = trailingInset, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = bookTitle,
                style = MaterialTheme.typography.titleMedium,
                fontFamily = FontFamily.Serif,
                color = colors.onBackground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(top = 2.dp).testTag("companion-subtitle"),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = "Close companion book")
        }
    }
}

@Composable
private fun CompanionTextEditionNotice(
    upgradeCandidate: CompanionCandidate?,
    horizontalPadding: Dp,
    onTryCandidate: (CompanionCandidate) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainerHigh,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .padding(start = 12.dp, end = if (upgradeCandidate != null) 4.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Text edition — no interior illustrations found",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (upgradeCandidate != null) {
                TextButton(
                    onClick = { onTryCandidate(upgradeCandidate) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Try ${candidateSizeLabel(upgradeCandidate)} edition",
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CompanionNearbyStrip(
    epub: EpubBook,
    currentDoc: Int,
    frontIllustrations: List<EpubIllustration>,
    nearby: List<EpubIllustration>,
    backIllustrations: List<EpubIllustration>,
    imageLoader: CompanionImageLoader?,
    horizontalPadding: Dp,
    onOpenIllustration: (EpubIllustration) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .height(116.dp)
            .testTag("companion-strip"),
        contentPadding = PaddingValues(horizontal = horizontalPadding),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (frontIllustrations.isNotEmpty()) {
            item(key = "chip-front-matter") {
                CompanionMatterChip(
                    label = "Front matter",
                    icon = Icons.Rounded.Map,
                    count = frontIllustrations.size,
                    selected = epub.documents.getOrNull(currentDoc)?.frontMatter == true,
                    onClick = { onOpenIllustration(frontIllustrations.first()) },
                )
            }
        }
        itemsIndexed(
            items = nearby,
            key = { index, item -> "thumb-${item.docIndex}-${item.orderInDoc}-${item.href}-$index" },
        ) { index, illustration ->
            val docLabel = companionDocumentLabel(epub, illustration.docIndex)
            val isCurrent = illustration.docIndex == currentDoc
            CompanionStripThumbnail(
                index = index,
                illustration = illustration,
                epub = epub,
                docLabel = docLabel,
                isCurrentChapter = isCurrent,
                imageLoader = imageLoader,
                onClick = { onOpenIllustration(illustration) },
            )
        }
        if (backIllustrations.isNotEmpty()) {
            item(key = "chip-end-matter") {
                CompanionMatterChip(
                    label = "End matter",
                    icon = Icons.Rounded.Outbox,
                    count = backIllustrations.size,
                    selected = epub.documents.getOrNull(currentDoc)?.backMatter == true,
                    onClick = { onOpenIllustration(backIllustrations.first()) },
                )
            }
        }
    }
}

@Composable
private fun CompanionMatterChip(
    label: String,
    icon: ImageVector,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val countText = if (count == 1) "1 image" else "$count images"
    val borderColor = if (selected) colors.primary else colors.outlineVariant.copy(alpha = 0.45f)
    val borderWidth = if (selected) 2.dp else 1.dp
    Column(
        modifier = Modifier
            .width(88.dp)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "$label, $countText"
                this.selected = selected
                if (selected) stateDescription = "Current chapter"
            },
    ) {
        Box(
            modifier = Modifier
                .size(width = 88.dp, height = 96.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.surfaceContainerHigh)
                .border(borderWidth, borderColor, RoundedCornerShape(12.dp))
                .padding(horizontal = 8.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = countText,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompanionStripThumbnail(
    index: Int,
    illustration: EpubIllustration,
    epub: EpubBook,
    docLabel: String,
    isCurrentChapter: Boolean,
    imageLoader: CompanionImageLoader?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bitmap by rememberCompanionThumbnail(imageLoader, epub, illustration)
    val isSvg = isSvgIllustration(epub, illustration)
    val shape = RoundedCornerShape(12.dp)
    val ringModifier = if (isCurrentChapter) {
        Modifier.border(2.dp, colors.primary, shape)
    } else {
        Modifier.border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), shape)
    }

    Column(
        modifier = Modifier
            .width(96.dp)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "Illustration ${index + 1}, $docLabel"
                selected = isCurrentChapter
                if (isCurrentChapter) stateDescription = "Current chapter"
            },
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(shape)
                .background(colors.surfaceContainerHigh)
                .then(ringModifier),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isSvg -> Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
                bitmap != null -> Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = docLabel,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = if (isCurrentChapter) colors.primary else colors.onSurfaceVariant,
            fontWeight = if (isCurrentChapter) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompanionChapterBar(
    chapterLabel: String,
    canPrevious: Boolean,
    canNext: Boolean,
    canJumpToMyChapter: Boolean,
    followListening: Boolean,
    horizontalPadding: Dp,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onJumpToMyChapter: () -> Unit,
    onOpenOverview: () -> Unit,
    onToggleFollow: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val edgeInset = (horizontalPadding - 12.dp).coerceAtLeast(4.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = edgeInset, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPrevious, enabled = canPrevious, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ChevronLeft, contentDescription = "Previous chapter")
        }
        Text(
            text = chapterLabel,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp).testTag("companion-chapter-bar-label"),
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onNext, enabled = canNext, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.ChevronRight, contentDescription = "Next chapter")
        }
        IconButton(onClick = onJumpToMyChapter, enabled = canJumpToMyChapter, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.MyLocation, contentDescription = "Jump to my chapter")
        }
        IconButton(onClick = onOpenOverview, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.GridView, contentDescription = "Illustration overview")
        }
        IconButton(
            onClick = onToggleFollow,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    selected = followListening
                    stateDescription = if (followListening) "On" else "Off"
                },
        ) {
            Icon(
                imageVector = if (followListening) Icons.Rounded.SyncLock else Icons.Rounded.Sync,
                contentDescription = if (followListening) "Follow listening on" else "Follow listening off",
                tint = if (followListening) colors.primary else colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CompanionImageView(
    modifier: Modifier,
    illustration: EpubIllustration,
    epub: EpubBook,
    archive: CompanionZipArchive?,
    imageLoader: CompanionImageLoader?,
    horizontalPadding: Dp,
    onShowInChapter: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val targetLongSide = with(density) { (maxOf(configuration.screenWidthDp, configuration.screenHeightDp).dp.roundToPx() * 2).coerceIn(512, 2048) }
    val isSvg = isSvgIllustration(epub, illustration)
    val bitmap by rememberCompanionFullBitmap(imageLoader, epub, illustration, targetLongSide)

    var scale by remember(illustration) { mutableFloatStateOf(1f) }
    var offset by remember(illustration) { mutableStateOf(Offset.Zero) }
    var imageRotation by remember(illustration) { mutableIntStateOf(0) }

    val chapterLabel = companionDocumentLabel(epub, illustration.docIndex)
    val caption = illustrationCaption(illustration, chapterLabel)

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isSvg && archive != null -> CompanionSvgWebView(
                    archive = archive,
                    epub = epub,
                    illustration = illustration,
                    modifier = Modifier.fillMaxSize().padding(horizontalPadding).graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                )
                bitmap != null -> {
                    // Printed maps are often scanned sideways. The box keeps the bitmap's own aspect; the fitted
                    // bounds follow the rotated footprint so a turned image never clips or stretches.
                    val density = LocalDensity.current
                    val sideways = imageRotation % 180 != 0
                    val boundWidth = if (sideways) bitmap!!.height else bitmap!!.width
                    val boundHeight = if (sideways) bitmap!!.width else bitmap!!.height
                    val availableWidth = with(density) { (maxWidth - horizontalPadding * 2).coerceAtLeast(1.dp).toPx() }
                    val availableHeight = with(density) { (maxHeight - 24.dp).coerceAtLeast(1.dp).toPx() }
                    val factor = minOf(availableWidth / boundWidth, availableHeight / boundHeight)
                    Image(
                        bitmap = bitmap!!.asImageBitmap(),
                        contentDescription = caption,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .width(with(density) { (bitmap!!.width * factor).toDp() })
                            .height(with(density) { (bitmap!!.height * factor).toDp() })
                            .graphicsLayer {
                                rotationZ = imageRotation.toFloat()
                                scaleX = scale
                                scaleY = scale
                                translationX = offset.x
                                translationY = offset.y
                            },
                    )
                }
                else -> Box(
                    modifier = Modifier
                        .size(160.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.surfaceContainerHigh),
                )
            }
            // A single touch surface above both renderers lets a fitted image yield a
            // one-finger drag to the pager, including when the artwork is a WebView.
            Box(
                Modifier.matchParentSize()
                    .pointerInput(illustration) {
                        detectTapGestures(onDoubleTap = {
                            scale = if (isSvg && scale == 1f) 2f else 1f
                            offset = Offset.Zero
                        })
                    }
                    .transformable(
                        state = rememberTransformableState { zoom, pan, _ ->
                            scale = (scale * zoom).coerceIn(1f, 5f)
                            offset = if (scale == 1f) Offset.Zero else offset + pan
                        },
                        canPan = { scale > 1f },
                    ),
            )
        }

        HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.4f))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = horizontalPadding, end = horizontalPadding, top = 12.dp, bottom = 8.dp),
        ) {
            Text(
                text = caption,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onBackground,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (chapterLabel != caption) Text(
                text = chapterLabel,
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!isSvg && bitmap != null) {
                    IconButton(
                        onClick = {
                            imageRotation = (imageRotation + 90) % 360
                            scale = 1f
                            offset = Offset.Zero
                        },
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "Rotate illustration" },
                    ) {
                        Icon(Icons.Rounded.ScreenRotation, null)
                    }
                    Spacer(Modifier.weight(1f))
                }
                TextButton(onClick = onShowInChapter, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Show in chapter")
                }
                TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Close")
                }
            }
        }
    }
}

@Composable
private fun CompanionOverviewSheet(
    epub: EpubBook,
    nonDecoration: List<EpubIllustration>,
    imageLoader: CompanionImageLoader?,
    upgradeCandidate: CompanionCandidate?,
    onSelectIllustration: (EpubIllustration) -> Unit,
    onTryCandidate: (CompanionCandidate) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val sheetHeight = LocalConfiguration.current.screenHeightDp.dp * 0.8f
    val sections = remember(epub, nonDecoration) {
        fun section(item: EpubIllustration) = when {
            epub.documents.getOrNull(item.docIndex)?.frontMatter == true -> 0
            epub.documents.getOrNull(item.docIndex)?.backMatter == true -> 2
            else -> 1
        }
        val ordered = nonDecoration.sortedWith(compareBy<EpubIllustration> { section(it) }.thenBy { it.docIndex }.thenBy { it.orderInDoc })
        listOf("Front matter", "Chapters", "End matter").mapIndexed { index, label ->
            CompanionOverviewSection(label, ordered.filter { section(it) == index })
        }.filter { it.items.isNotEmpty() }
    }

    SheetSystemBars()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .testTag("companion-overview"),
        dragHandle = {
            Column(Modifier.fillMaxWidth().testTag("companion-overview-header")) {
                Box(Modifier.fillMaxWidth().height(28.dp), contentAlignment = Alignment.Center) {
                    Surface(
                        Modifier.size(32.dp, 4.dp),
                        shape = RoundedCornerShape(2.dp),
                        color = colors.onSurfaceVariant.copy(alpha = 0.4f),
                    ) {}
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Illustrations (${nonDecoration.size})",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "Close illustrations" },
                    ) {
                        Icon(Icons.Rounded.Close, null)
                    }
                }
                HorizontalDivider()
            }
        },
    ) {
        if (nonDecoration.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "This edition has no interior illustrations. It still works as a reading companion.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
                if (upgradeCandidate != null) {
                    FilledTonalButton(
                        onClick = { onTryCandidate(upgradeCandidate) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Try ${candidateSizeLabel(upgradeCandidate)} edition")
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxWidth().heightIn(max = sheetHeight),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                sections.forEach { section ->
                    item(key = "header-${section.label}", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            text = section.label,
                            modifier = Modifier.padding(top = if (section === sections.first()) 0.dp else 10.dp),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    items(
                        items = section.items,
                        key = { item -> "grid-${item.docIndex}-${item.orderInDoc}-${item.href}" },
                    ) { illustration ->
                        CompanionOverviewCell(
                            illustration = illustration,
                            epub = epub,
                            imageLoader = imageLoader,
                            onClick = { onSelectIllustration(illustration) },
                        )
                    }
                }
            }
        }
    }
}

private data class CompanionOverviewSection(val label: String, val items: List<EpubIllustration>)

@Composable
private fun CompanionOverviewCell(
    illustration: EpubIllustration,
    epub: EpubBook,
    imageLoader: CompanionImageLoader?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bitmap by rememberCompanionThumbnail(imageLoader, epub, illustration)
    val isSvg = isSvgIllustration(epub, illustration)
    val docLabel = companionDocumentLabel(epub, illustration.docIndex)
    val caption = illustrationCaption(illustration, docLabel)
    val shape = RoundedCornerShape(12.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "$caption, $docLabel"
            },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(shape)
                .background(colors.surfaceContainerHigh)
                .border(1.dp, colors.outlineVariant.copy(alpha = 0.35f), shape),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isSvg -> Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(28.dp),
                )
                bitmap != null -> Image(
                    bitmap = bitmap!!.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = caption,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (caption != docLabel) Text(
            text = docLabel,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun CompanionNonReadyBody(
    state: CompanionState,
    bookTitle: String,
    horizontalPadding: Dp,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier.padding(horizontal = horizontalPadding, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.widthIn(max = 320.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state) {
                CompanionState.Idle, CompanionState.Searching -> {
                    CircularProgressIndicator(modifier = Modifier.size(36.dp))
                    Text(
                        text = "Looking for an illustrated edition of $bookTitle…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onBackground,
                        textAlign = TextAlign.Center,
                    )
                }
                is CompanionState.Downloading -> {
                    val total = state.total?.takeIf { it > 0L }
                    if (total != null) {
                        LinearProgressIndicator(
                            progress = { (state.bytes.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        text = state.candidate.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onBackground,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (total != null) {
                            "${formatCompanionMb(state.bytes)} of ${formatCompanionMb(total)}"
                        } else {
                            "${formatCompanionMb(state.bytes)} downloaded"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "Library Genesis can be slow (minutes for illustrated editions).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                CompanionState.Analyzing -> {
                    CircularProgressIndicator(modifier = Modifier.size(36.dp))
                    Text(
                        text = "Mapping chapters and illustrations…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onBackground,
                        textAlign = TextAlign.Center,
                    )
                }
                is CompanionState.NotFound -> {
                    Icon(
                        imageVector = Icons.Rounded.SearchOff,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = "No EPUB edition found on Library Genesis",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    val formats = state.alternatives
                        .map { it.extension.trim().lowercase(Locale.ROOT) }
                        .filter { it.isNotEmpty() }
                        .distinct()
                    if (formats.isNotEmpty()) {
                        Text(
                            text = "Only other formats were found: ${formats.joinToString(", ")}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    CompanionTerminalActions(onRetry = onRetry, onClose = onClose)
                }
                CompanionState.Unreachable -> {
                    Icon(
                        imageVector = Icons.Rounded.CloudOff,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = "Library Genesis is unreachable right now.",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    CompanionTerminalActions(onRetry = onRetry, onClose = onClose)
                }
                is CompanionState.Error -> {
                    Icon(
                        imageVector = Icons.Rounded.ErrorOutline,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(36.dp),
                    )
                    Text(
                        text = cleanCompanionErrorMessage(state.message),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onBackground,
                        textAlign = TextAlign.Center,
                    )
                    CompanionTerminalActions(onRetry = onRetry, onClose = onClose)
                }
                is CompanionState.Ready -> Unit
            }
        }
    }
}

@Composable
private fun CompanionTerminalActions(
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Try again")
        }
        TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) {
            Text("Close")
        }
    }
}

private fun nonReadySubtitle(state: CompanionState): String = when (state) {
    CompanionState.Idle, CompanionState.Searching -> "Searching Library Genesis…"
    is CompanionState.Downloading -> "Downloading companion EPUB…"
    CompanionState.Analyzing -> "Preparing chapters and illustrations…"
    is CompanionState.NotFound, CompanionState.Unreachable, is CompanionState.Error -> "Companion book"
    is CompanionState.Ready -> ""
}

internal fun findAudioChapterMatch(model: CompanionModel, currentChapterIndex: Int): AudioChapterMatch? =
    model.chapters.firstOrNull { it.index == currentChapterIndex }

/** Publisher `alt` text is often a file code ("f0010-01", "00009"); prefer a real caption, else the chapter. */
internal fun illustrationCaption(illustration: EpubIllustration, docLabel: String): String {
    illustration.caption.trim().takeIf { it.isNotEmpty() }?.let { return it }
    illustration.alt.trim().takeIf { it.isNotEmpty() && !looksLikeFileCode(it) && !it.equals(docLabel, ignoreCase = true) }
        ?.let { return it }
    return docLabel
}

internal fun looksLikeFileCode(text: String): Boolean {
    val value = text.trim()
    if ('_' in value) return true
    val digits = value.count { it.isDigit() }
    if (digits == 0) return value.length < 3
    val letters = value.count { it.isLetter() }
    return letters == 0 || letters <= 5 || digits >= letters
}

internal fun companionDocumentLabel(
    epub: EpubBook,
    docIndex: Int,
    match: AudioChapterMatch? = null,
): String {
    val doc = epub.documents.getOrNull(docIndex)
    val base = match?.toc?.label?.takeIf { it.isNotBlank() }
        ?: doc?.let { d -> epub.toc.firstOrNull { it.href == d.href }?.label?.takeIf { it.isNotBlank() } }
        ?: doc?.title?.takeIf { it.isNotBlank() }
        ?: "Chapter ${docIndex + 1}"
    return if (match?.approximate == true) "$base (approx.)" else base
}

internal data class CompanionChapterTarget(val docIndex: Int, val fragment: String?)

internal fun buildChapterNavTargets(epub: EpubBook): List<CompanionChapterTarget> {
    val fromToc = epub.toc.mapNotNull { entry ->
        epub.documents.indexOfFirst { it.href == entry.href }.takeIf { it >= 0 }
            ?.let { CompanionChapterTarget(it, entry.fragment) }
    }.distinct()
    return fromToc.ifEmpty { epub.documents.indices.map { CompanionChapterTarget(it, null) } }
}

private fun findUpgradeCandidate(model: CompanionModel): CompanionCandidate? {
    val currentSize = model.candidate.sizeBytes ?: 0L
    return model.alternatives.firstOrNull { alt ->
        alt.extension.equals("epub", ignoreCase = true) &&
            (alt.illustratedQuery || ((alt.sizeBytes ?: 0L) > currentSize))
    }
}

private fun candidateSizeLabel(candidate: CompanionCandidate): String =
    candidate.sizeText.trim().takeIf { it.isNotEmpty() }
        ?: candidate.sizeBytes?.let(::formatCompanionMb)
        ?: "larger"

internal fun formatCompanionMb(bytes: Long): String =
    String.format(Locale.US, "%.1f MB", bytes.coerceAtLeast(0L) / 1_000_000.0)

@Composable
private fun CompanionDialogSystemBars() {
    SheetSystemBars()
    val view = LocalView.current
    val colors = MaterialTheme.colorScheme
    val dark = colors.isDark
    val bgArgb = colors.background.toArgb()
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        window.setBackgroundDrawable(ColorDrawable(bgArgb))
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

internal fun cleanCompanionErrorMessage(raw: String): String {
    val cleaned = raw
        .replace(Regex("\\b([a-zA-Z_][a-zA-Z0-9_]*\\.)+[A-Z][A-Za-z0-9_$]*(Exception|Error)\\b:?\\s*"), "")
        .replace(Regex("^\\s*[A-Z][A-Za-z0-9_$]*(Exception|Error):?\\s*"), "")
        .trim()
    return cleaned.ifBlank { "Could not open the companion book." }
}
