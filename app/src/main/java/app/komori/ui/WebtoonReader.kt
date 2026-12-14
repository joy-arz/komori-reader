package app.komori.ui

import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.clipToBounds
import app.komori.domain.ReaderContinuity

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListItemInfo
import kotlin.math.abs
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.data.ImageFormats
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.request.CachePolicy
import androidx.compose.ui.platform.LocalContext
import app.komori.data.ChapterFiles
import app.komori.data.pageFile
import app.komori.data.repairMarker
import app.komori.data.ContentFailure
import app.komori.data.automaticRetryAllowed
import app.komori.data.connectionMessage
import app.komori.data.requiresSourceAction
import app.komori.data.retryAtMillis
import app.komori.data.sourceKey
import app.komori.domain.Release
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private data class WebtoonAnchor(val key: String, val scrollOffset: Int, val beforeLayout: LazyListLayoutInfo)
private enum class OpeningAnchor { Waiting, Applied, Abandoned }

private class ScrollImage(val file: File, val geometry: WebtoonPageGeometry, replacement: Long = 0L) {
    val strips get() = geometry.strips
    val revision = WebtoonStripCache.revision(file, replacement)
    private val modified = file.lastModified()
    private val length = file.length()
    fun stillAvailable() = file.isFile && file.lastModified() == modified && file.length() == length
}

private val replacementRevision = AtomicLong()
private data class PageReload(val release: Release, val page: Int, val repair: Boolean, val revision: Long)

private fun scrollImage(file: File, page: Int, revision: Long = 0L): ScrollImage {
    val info = ImageFormats.info(file) ?: throw ContentFailure(
        "Could not decode page ${page + 1}. Retry manually or use another release.")
    return ScrollImage(file, WebtoonPageGeometry(info.width, info.height, info.canAnimate), revision)
}

private suspend fun savedScrollImages(vm: ReaderViewModel, chapter: Release): Map<String, ScrollImage> =
    withContext(Dispatchers.IO) {
        val saved = vm.app.dao.download(chapter.id)
        if (saved?.state != "Complete" || saved.total != chapter.pages) return@withContext emptyMap()
        ChapterFiles.tryLocked(chapter.id) {
            val download = vm.app.dao.download(chapter.id)
            if (download?.state != "Complete" || download.total != chapter.pages) return@tryLocked emptyMap()
            buildMap {
                for (page in 0 until chapter.pages) {
                    currentCoroutineContext().ensureActive()
                    if (repairMarker(vm.app, chapter.id, page).exists()) continue
                    val file = pageFile(vm.app, chapter.id, page)
                    ImageFormats.info(file)?.let { info ->
                        put("${chapter.id}|$page", ScrollImage(file, WebtoonPageGeometry(info.width, info.height, info.canAnimate)))
                    }
                }
            }
        } ?: emptyMap()
    }

@Composable
internal fun ChapterSeparator(label: String) {
    Row(
        Modifier.fillMaxWidth()
            .background(Color.Black)
            .padding(horizontal = 24.dp, vertical = 24.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f), color = Color(0xFF29382F))
        Surface(
            shape = RoundedCornerShape(50),
            color = Color(0xFF101713),
            border = BorderStroke(1.dp, Color(0xFF29382F)),
        ) {
            Text(
                label,
                Modifier.widthIn(max = 240.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = Color(0xFFD7DFD8),
                maxLines = 2,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(Modifier.weight(1f), color = Color(0xFF29382F))
    }
}

/** A bounded previous/current/next window. Only visible strips allocate image decoders. */
@OptIn(FlowPreview::class)
@Composable
fun WebtoonReader(
    vm: ReaderViewModel,
    chapter: Release,
    modifier: Modifier = Modifier,
    onTap: () -> Unit = {},
    controlBounds: () -> Rect? = { null },
    onLongPressPage: (Release, Int) -> Unit = { _, _ -> },
    state: LazyListState? = null,
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val chapterFeed by vm.chapters.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val titlePreferences by vm.preferences.collectAsStateWithLifecycle()
    val shelf by vm.shelf.collectAsStateWithLifecycle()
    val initialChapter = remember { chapter }
    val session = remember { vm.readerSession.value }
    val initialPage = remember { vm.readerPage.value }
    val initialFraction = remember { vm.readerScroll.value }
    var window by remember { mutableStateOf(listOf(initialChapter)) }
    val images = remember { mutableStateMapOf<String, ScrollImage>() }
    val reloads = remember { mutableStateMapOf<String, PageReload>() }
    val pageErrors = remember { mutableStateMapOf<String, Exception>() }
    val decodedItems = remember { mutableStateMapOf<String, ScrollImage>() }
    val completedChapters = remember { mutableSetOf<String>() }
    var initialized by remember { mutableStateOf(false) }
    LaunchedEffect(initialChapter.id, session) {
        val saved = savedScrollImages(vm, initialChapter)
        withContext(Dispatchers.Main.immediate) {
            images.putAll(saved)
            initialized = true
        }
    }
    val defaultList = remember { LazyListState(initialPage + 1) }
    val list = state ?: defaultList
    val cacheOwner = remember { Any() }
    var openingAnchor by remember { mutableStateOf(OpeningAnchor.Waiting) }
    val tracking = openingAnchor != OpeningAnchor.Waiting
    var pendingAnchor by remember { mutableStateOf<WebtoonAnchor?>(null) }
    var retainedAnchor by remember { mutableStateOf<WebtoonAnchor?>(null) }
    var lastAfterGesture by remember { mutableStateOf<Triple<Release, Int, Float>?>(null) }
    val openingScroll = remember(list) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (openingAnchor == OpeningAnchor.Waiting && source == NestedScrollSource.UserInput && consumed.y != 0f) {
                    openingAnchor = OpeningAnchor.Abandoned
                    retainedAnchor = null
                    pendingAnchor = null
                }
                return Offset.Zero
            }
        }
    }
    fun anchorIndex(key: String): Int? {
        val pageKey = key.substringBeforeLast('|')
        val strip = key.substringAfterLast('|').toIntOrNull() ?: return null
        var index = 1
        window.forEachIndexed { chapterIndex, release ->
            if (chapterIndex > 0) index++
            repeat(release.pages.coerceAtLeast(0)) { page ->
                val prefix = "${release.id}|$page"
                val strips = images[prefix]?.strips ?: 1
                if (prefix == pageKey) return index + strip.coerceIn(0, strips - 1)
                index += strips
            }
        }
        return null
    }
    fun requestAnchor(anchor: WebtoonAnchor) {
        val index = anchorIndex(anchor.key) ?: return
        retainedAnchor = anchor
        pendingAnchor = anchor.copy(beforeLayout = list.layoutInfo)
        list.requestScrollToItem(index, anchor.scrollOffset)
    }
    fun retainedPosition(): WebtoonAnchor? {
        val target = retainedAnchor ?: return null
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == target.key }
        if (list.isScrollInProgress || item == null || item.offset != -target.scrollOffset) {
            retainedAnchor = null
            return null
        }
        return target
    }
    fun updateWindow(value: List<Release>) {
        val anchor = pendingAnchor ?: retainedPosition() ?: if (!list.isScrollInProgress)
            list.layoutInfo.visibleItemsInfo.firstOrNull { it.key.toString().split('|').size == 3 }?.let {
                WebtoonAnchor(it.key.toString(), -it.offset, list.layoutInfo)
            } else null
        window = value
        anchor?.let(::requestAnchor)
    }
    var nextError by remember { mutableStateOf<Exception?>(null) }
    var nextLoading by remember { mutableStateOf(false) }
    var nextAttempt by remember { mutableIntStateOf(0) }
    val head = window.first()
    var previousError by remember { mutableStateOf<Exception?>(null) }
    var previousLoading by remember { mutableStateOf(false) }
    var previousAttempt by remember { mutableIntStateOf(0) }
    val allowedGaps = remember { mutableStateListOf<String>() }
    val previous = remember(head, chapterFeed, downloads, titlePreferences, shelf, settings) { vm.previousChapter(head) }
    val tail = window.last()
    val next =
        remember(tail, chapterFeed, downloads, titlePreferences, shelf, settings) { vm.nextChapter(tail) }
    val nextCountdown =
        key(tail.id) {
            imageRetryCountdown(
                nextError != null && automaticRetryAllowed(nextError),
                settings.retrySeconds,
                retryAtMillis(nextError),
            ) {
                nextAttempt++
            }
        }

    LaunchedEffect(tail.id, next?.id, settings.continuousChapters, settings.gapWarnings, allowedGaps.toList(), nextAttempt) {
        nextError = null
        if (!settings.continuousChapters || next == null ||
            (settings.gapWarnings && ReaderContinuity.gap(tail, next) != null && next.id !in allowedGaps)) return@LaunchedEffect
        snapshotFlow {
                val visible = list.layoutInfo.visibleItemsInfo
                val current = visible.firstOrNull { it.key.toString().split('|').size == 3 }
                window.size < 4 && pendingAnchor == null && current?.key?.toString()?.substringBefore('|') == tail.id && visible.any {
                    val parts = it.key.toString().split('|')
                    parts.size == 3 && parts[0] == tail.id &&
                        (parts[1].toIntOrNull() ?: -1) >= tail.pages - 2
                }
            }
            .first { it }
        nextLoading = true
        try {
            val resolved = vm.resolveChapter(next, session = session)
            val saved = savedScrollImages(vm, resolved)
            snapshotFlow { window.size < 4 }.first { it }
            withContext(Dispatchers.Main.immediate) {
                if (vm.readerSession.value == session && window.none { it.id == resolved.id }) {
                    images.putAll(saved)
                    updateWindow(window + resolved)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            nextError = e
        } finally {
            nextLoading = false
        }
    }

    LaunchedEffect(head.id, previous?.id, settings.continuousChapters, previousAttempt, tracking) {
        previousError = null
        if (!tracking || !settings.continuousChapters || previous == null) return@LaunchedEffect
        snapshotFlow { window.size < 4 && pendingAnchor == null && !list.isScrollInProgress && list.firstVisibleItemIndex <= 2 }.first { it }
        // Gaps warn only in the forward reading direction, like paged/volume navigation.
        previousLoading = true
        try {
            val resolved = vm.resolveChapter(previous, session = session)
            val saved = savedScrollImages(vm, resolved)
            snapshotFlow { window.size < 4 && !list.isScrollInProgress }.first { it }
            withContext(Dispatchers.Main.immediate) {
                if (vm.readerSession.value == session && window.none { it.id == resolved.id }) {
                    images.putAll(saved)
                    updateWindow(listOf(resolved) + window)
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { previousError = e }
        finally { previousLoading = false }
    }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(modifier.fillMaxWidth().clipToBounds().readerCenterTap(controlBounds,
        onTap = onTap,
        onLongPress = { point ->
            if (zoom <= 1.01f) {
                val item = list.layoutInfo.visibleItemsInfo.firstOrNull {
                    point.y >= it.offset && point.y < it.offset + it.size
                }
                val parts = item?.key?.toString()?.split('|')
                if (parts?.size == 3) {
                    val release = window.find { it.id == parts[0] }
                    val page = parts[1].toIntOrNull()
                    if (release != null && page != null) onLongPressPage(release, page)
                }
            }
        })) {
        val viewportWidth = with(LocalDensity.current) { maxWidth.toPx() }
        val viewportHeight = with(LocalDensity.current) { maxHeight.toPx() }
        val zoomState = rememberTransformableState { factor, movement, _ ->
            zoom = (zoom * factor).coerceIn(1f, 3f)
            val moved = pan + movement
            pan = Offset(moved.x.coerceIn(-viewportWidth * (zoom - 1) / 2, viewportWidth * (zoom - 1) / 2),
                moved.y.coerceIn(-viewportHeight * (zoom - 1) / 2, viewportHeight * (zoom - 1) / 2))
        }
        val widthPixels = with(LocalDensity.current) { maxWidth.roundToPx().toFloat() }
        val currentWidth by rememberUpdatedState(widthPixels)
        val placeholderPixels = with(LocalDensity.current) { 420.dp.roundToPx() }
        fun isDecoded(item: LazyListItemInfo): Boolean {
            val key = item.key.toString()
            return decodedItems[key]?.let { images[key.substringBeforeLast('|')] === it } == true
        }
        fun measuredAnchor(target: WebtoonAnchor): LazyListItemInfo? {
            val index = anchorIndex(target.key) ?: return null
            val strip = target.key.substringAfterLast('|').toIntOrNull() ?: return null
            val image = images[target.key.substringBeforeLast('|')]
            val expectedHeight = image?.geometry?.displayedHeight(strip, currentWidth) ?: placeholderPixels
            return list.layoutInfo.visibleItemsInfo.firstOrNull {
                it.key == target.key && it.index == index && abs(it.size - expectedHeight) <= 1 &&
                    (it.offset == -target.scrollOffset || !list.canScrollForward || !list.canScrollBackward)
            }
        }
        fun publishImage(key: String, image: ScrollImage) {
            val old = images[key]
            val layout = list.layoutInfo
            // If the opening placeholder is still partly visible, growing it must not
            // push the later image the reader scrolled to off screen.
            val laterAnchor = if (old == null && openingAnchor == OpeningAnchor.Abandoned &&
                key == "${initialChapter.id}|$initialPage") {
                layout.visibleItemsInfo.firstOrNull { isDecoded(it) && it.key.toString().substringBeforeLast('|') != key }
            } else null
            var anchor = laterAnchor?.let { WebtoonAnchor(it.key.toString(), -it.offset, layout) }
                ?: pendingAnchor ?: retainedPosition() ?: layout.visibleItemsInfo.firstOrNull()?.let {
                WebtoonAnchor(it.key.toString(), -it.offset, layout)
            }
            val target = anchor
            if (target?.key?.substringBeforeLast('|') == key) {
                val oldStrip = target.key.substringAfterLast('|').toInt()
                anchor = if (old != null) {
                    val replacement = image.geometry.replace(old.geometry, oldStrip, target.scrollOffset, currentWidth)
                    target.copy(key = "$key|${replacement.strip}", scrollOffset = replacement.pixels)
                } else if (target.scrollOffset >= image.geometry.displayedHeight(0, currentWidth)) {
                    target.copy(scrollOffset = 0)
                } else target
            }
            images[key] = image
            // A placeholder keeps its key when it becomes strip zero; only intervene
            // for a now-invalid offset (or an already pending anchor).
            if (laterAnchor != null || old != null || anchor != target || pendingAnchor != null || retainedAnchor != null)
                anchor?.let(::requestAnchor)
        }
        fun reloadPage(key: String, release: Release, page: Int, repair: Boolean) {
            if (reloads[key] != null) return
            pageErrors.remove(key)
            reloads[key] = PageReload(release, page, repair, replacementRevision.incrementAndGet())
        }
        for ((pageKey, request) in reloads) {
            key(request.revision) {
                LaunchedEffect(request) {
                    val lease = Any()
                    vm.pinReaderPages(lease, listOf(request.release to request.page))
                    try {
                        if (request.repair) vm.invalidateCachedPage(request.release, request.page)
                        val file = vm.pageFileFor(request.release, request.page)
                        val image = withContext(Dispatchers.IO) { scrollImage(file, request.page, request.revision) }
                        snapshotFlow { list.isScrollInProgress }.first { !it }
                        if (reloads[pageKey] == request) publishImage(pageKey, image)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (reloads[pageKey] == request) pageErrors[pageKey] = e
                    } finally {
                        if (reloads[pageKey] == request) reloads.remove(pageKey)
                        vm.releaseReaderPages(lease)
                    }
                }
            }
        }
        fun position(flushPending: Boolean = false): Triple<Release, Int, Float>? {
            val pending = pendingAnchor
            if (pending != null && !flushPending) return null
            val abandoned = openingAnchor == OpeningAnchor.Abandoned
            val anchor = pending?.takeIf { !abandoned && (measuredAnchor(it) == null || list.layoutInfo === it.beforeLayout) }
            val items = list.layoutInfo.visibleItemsInfo
            val retained = retainedAnchor.takeIf { abandoned }
            val item = items.firstOrNull {
                retained != null && it.key == retained.key && it.offset == -retained.scrollOffset && isDecoded(it)
            } ?: items.firstOrNull {
                it.key.toString().split('|').size == 3 && (!abandoned || isDecoded(it))
            }
            val parts = (anchor?.key ?: item?.key?.toString() ?: return null).split('|')
            if (parts.size != 3) return null
            val release = window.find { it.id == parts[0] } ?: return null
            val page = parts[1].toIntOrNull() ?: return null
            val strip = parts[2].toIntOrNull() ?: return null
            val image = images["${release.id}|$page"] ?: return null
            val offset = anchor?.scrollOffset ?: (-item!!.offset).coerceAtLeast(0)
            if (strip !in 0 until image.strips) return null
            return Triple(release, page, image.geometry.fraction(strip, offset, currentWidth))
        }
        LaunchedEffect(list) {
            snapshotFlow {
                pendingAnchor?.takeIf {
                    list.layoutInfo !== it.beforeLayout && measuredAnchor(it) != null
                }
            }.filterNotNull().collect { target ->
                withContext(Dispatchers.Main.immediate) {
                    if (pendingAnchor == target) {
                        measuredAnchor(target)?.let {
                            retainedAnchor = target.copy(scrollOffset = -it.offset, beforeLayout = list.layoutInfo)
                            pendingAnchor = null
                        }
                    }
                }
            }
        }
        LaunchedEffect(list) {
            snapshotFlow { list.isScrollInProgress }.filter { it }.collect {
                withContext(Dispatchers.Main.immediate) {
                    if (list.isScrollInProgress) {
                        retainedAnchor = null
                        pendingAnchor = null
                    }
                }
            }
        }
        LaunchedEffect(images["${initialChapter.id}|$initialPage"], widthPixels, openingAnchor) {
            if (openingAnchor != OpeningAnchor.Waiting) return@LaunchedEffect
            val image = images["${initialChapter.id}|$initialPage"] ?: return@LaunchedEffect
            snapshotFlow { list.isScrollInProgress }.first { !it }
            if (openingAnchor == OpeningAnchor.Waiting && vm.readerSession.value == session) {
                val offset = image.geometry.restore(initialFraction, widthPixels)
                val preceding = (0 until initialPage).sumOf { images["${initialChapter.id}|$it"]?.strips ?: 1 }
                list.scrollToItem(1 + preceding + offset.strip, offset.pixels)
                if (openingAnchor == OpeningAnchor.Waiting) openingAnchor = OpeningAnchor.Applied
            }
        }
        LaunchedEffect(tracking) {
            if (tracking)
                snapshotFlow { position() to list.isScrollInProgress }
                    .map { (position, scrolling) ->
                        if (position != null && openingAnchor == OpeningAnchor.Abandoned) lastAfterGesture = position
                        position?.let { it to scrolling }
                    }
                    .filterNotNull()
                    .distinctUntilChanged()
                    .debounce(150)
                    .collect { (position, scrolling) ->
                        val (release, page, fraction) = position
                        withContext(Dispatchers.Main.immediate) {
                            if (pendingAnchor != null) return@withContext
                            vm.scrollChapterPosition(release, page, fraction, session)
                            val index = window.indexOfFirst { it.id == release.id }
                            if (!scrolling && !list.isScrollInProgress && (index > 1 || window.size > 3)) {
                                updateWindow(window.drop((index - 1).coerceAtLeast(0)).take(3))
                                val retained = window.map { it.id }.toSet()
                                images.keys
                                    .filter { it.substringBefore('|') !in retained }
                                    .forEach {
                                        images.remove(it)
                                        pageErrors.remove(it)
                                        reloads.remove(it)
                                    }
                            }
                        }
                    }
        }
        LaunchedEffect(list, window) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                val parts = item.key.toString().split('|')
                if (parts.size != 3) null else window.find { it.id == parts[0] }?.let { release ->
                    parts[1].toIntOrNull()?.let { release to it }
                }
            }.distinct() }.distinctUntilChanged().collect { vm.pinReaderPages(cacheOwner, it) }
        }
        LaunchedEffect(list, session) {
            snapshotFlow {
                if (openingAnchor == OpeningAnchor.Waiting || pendingAnchor != null) return@snapshotFlow emptyList()
                val layout = list.layoutInfo
                window.mapNotNull { release ->
                    if (!vm.hasReaderEnd(release, session)) return@mapNotNull null
                    val key = "${release.id}|${release.pages - 1}"
                    val image = images[key] ?: return@mapNotNull null
                    val lastStrip = "$key|${image.strips - 1}"
                    if (reloads[key] != null || pageErrors[key] != null || decodedItems[lastStrip] !== image)
                        return@mapNotNull null
                    val visibleEnd = layout.visibleItemsInfo.any {
                        val end = it.offset.toLong() + it.size
                        it.key == lastStrip && end > layout.viewportStartOffset && end <= layout.viewportEndOffset
                    }
                    if (visibleEnd) release to image else null
                }
            }.collect { rendered ->
                for ((release, image) in rendered) {
                    if (release.id in completedChapters) continue
                    val pageKey = "${release.id}|${release.pages - 1}"
                    val stripKey = "$pageKey|${image.strips - 1}"
                    val layout = list.layoutInfo
                    val visibleEnd = layout.visibleItemsInfo.any {
                        val end = it.offset.toLong() + it.size
                        it.key == stripKey && end > layout.viewportStartOffset && end <= layout.viewportEndOffset
                    }
                    if (openingAnchor != OpeningAnchor.Waiting && pendingAnchor == null && visibleEnd && images[pageKey] === image &&
                        decodedItems[stripKey] === image && reloads[pageKey] == null && pageErrors[pageKey] == null
                    ) vm.completeVisibleChapter(release, session) { completedChapters.add(release.id) }
                }
            }
        }
        fun flushCheckpoint() {
            if (openingAnchor != OpeningAnchor.Waiting)
                (position(flushPending = true) ?: lastAfterGesture)?.let { (release, page, fraction) ->
                    vm.scrollChapterPosition(release, page, fraction, session, flush = true)
                }
        }
        val currentCheckpoint by rememberUpdatedState(::flushCheckpoint)
        DisposableEffect(vm, session) {
            vm.setWebtoonCheckpoint(session) { currentCheckpoint() }
            onDispose {
                vm.setWebtoonCheckpoint(session, null)
                currentCheckpoint()
                vm.releaseReaderPages(cacheOwner)
            }
        }
        if (initialized) LazyColumn(state = list, modifier = Modifier.fillMaxSize().background(Color.Black)
            .nestedScroll(openingScroll)
            .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y)
            .transformable(zoomState, canPan = { zoom > 1f })) {
            item(key = "previous-chapter") {
                Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (previousLoading) CircularProgressIndicator(Modifier.size(24.dp))
                    if (previousError != null) {
                        Text(connectionMessage(previousError!!), color = Color.LightGray)
                        if (requiresSourceAction(previousError)) VerifySourceButton(vm, sourceKey(head.mangaId))
                    }
                    if (previous != null && settings.continuousChapters) {
                        TextButton(onClick = {
                            vm.resetChapterRetries(previous)
                            previousAttempt++
                        }) { Text(if (previousError != null) "Retry previous chapter" else "Load previous chapter") }
                    }
                }
            }
            window.forEachIndexed { index, release ->
                if (index > 0)
                    item(key = "chapter-${release.id}") { ChapterSeparator(release.label) }
                repeat(release.pages.coerceAtLeast(0)) { page ->
                    val imageKey = "${release.id}|$page"
                    val image = images[imageKey]
                    if (image == null)
                        item(key = "$imageKey|0") {
                            val pageLease = remember { Any() }
                            DisposableEffect(release.id, page) {
                                vm.pinReaderPages(pageLease, listOf(release to page))
                                onDispose { vm.releaseReaderPages(pageLease) }
                            }
                            var failure by remember { mutableStateOf<Exception?>(null) }
                            var attempt by remember { mutableIntStateOf(0) }
                            val countdown =
                                imageRetryCountdown(
                                    failure != null && automaticRetryAllowed(failure),
                                    settings.retrySeconds,
                                    retryAtMillis(failure),
                                ) {
                                    attempt++
                                }
                            LaunchedEffect(attempt) {
                                failure = null
                                try {
                                    if (attempt > 0) vm.invalidateCachedPage(release, page)
                                    val file = vm.pageFileFor(release, page)
                                    vm.prefetchAfter(release, page)
                                    val revision = if (attempt > 0) replacementRevision.incrementAndGet() else 0L
                                    val image = withContext(Dispatchers.IO) { scrollImage(file, page, revision) }
                                    if (imageKey == "${initialChapter.id}|$initialPage" && openingAnchor == OpeningAnchor.Abandoned)
                                        snapshotFlow { list.isScrollInProgress }.first { !it }
                                    withContext(Dispatchers.Main.immediate) { publishImage(imageKey, image) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    failure = e
                                }
                            }
                            Column(
                                Modifier.fillMaxWidth().height(420.dp).padding(24.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text("${release.label} · Page ${page + 1}", color = Color.LightGray)
                                if (failure == null)
                                    CircularProgressIndicator(Modifier.padding(16.dp))
                                else {
                                    Text(connectionMessage(failure!!), color = Color.White)
                                    if (requiresSourceAction(failure))
                                        VerifySourceButton(vm, sourceKey(release.mangaId))
                                    if (countdown > 0)
                                        Text(
                                            "Retrying this page in ${countdown}s",
                                            color = Color.LightGray,
                                        )
                                    Button(
                                        onClick = {
                                            vm.resetPageRetries(release, page)
                                            attempt++
                                        }
                                    ) {
                                        Text("Retry page now")
                                    }
                                }
                            }
                        }
                    else
                        repeat(image.strips) { strip ->
                            item(key = "$imageKey|$strip") {
                                val pageLease = remember { Any() }
                                DisposableEffect(release.id, page) {
                                    vm.pinReaderPages(pageLease, listOf(release to page))
                                    onDispose { vm.releaseReaderPages(pageLease) }
                                }
                                val geometry = image.geometry
                                val top = geometry.top(strip)
                                val bottom = geometry.bottom(strip)
                                val loading = reloads[imageKey] != null
                                val failure = pageErrors[imageKey]
                                val countdown = imageRetryCountdown(
                                    failure != null && automaticRetryAllowed(failure),
                                    settings.retrySeconds,
                                    retryAtMillis(failure),
                                ) { reloadPage(imageKey, release, page, repair = true) }
                                val displayWidth = with(LocalDensity.current) { maxWidth.roundToPx() }
                                val height = with(LocalDensity.current) {
                                    geometry.displayedHeight(strip, displayWidth.toFloat()).toDp()
                                }
                                Box(Modifier.fillMaxWidth().height(height)) {
                                    var decoded by remember(image, displayWidth.takeUnless { geometry.animated }, loading) { mutableStateOf(false) }
                                    if (!loading) {
                                        val file = image.file
                                        var available by remember(image) { mutableStateOf(false) }
                                        LaunchedEffect(image) {
                                            available = withContext(Dispatchers.IO) { image.stillAvailable() }
                                            if (!available && images[imageKey] === image && pageErrors[imageKey] == null)
                                                reloadPage(imageKey, release, page, repair = false)
                                        }
                                        fun decodeFailed(message: String) {
                                            if (images[imageKey] === image && reloads[imageKey] == null)
                                                pageErrors[imageKey] = ContentFailure(message)
                                        }
                                        if (available && geometry.animated) {
                                            val context = LocalContext.current
                                            val request = remember(image) { ImageRequest.Builder(context).data(file)
                                                .size(1024, 2048).allowHardware(false).memoryCachePolicy(CachePolicy.DISABLED).build() }
                                            AsyncImage(request, "${release.label}, page ${page + 1}", Modifier.fillMaxSize(),
                                                contentScale = ContentScale.FillBounds,
                                                onSuccess = { decoded = true },
                                                onError = { decodeFailed("Could not decode this animation. Retry this page.") })
                                        } else if (available) {
                                            val stripKey = WebtoonStripCache.key(file, top, bottom, displayWidth, image.revision)
                                            var bitmap by remember(stripKey) { mutableStateOf(WebtoonStripCache.peek(stripKey)) }
                                            LaunchedEffect(image, stripKey) {
                                                try {
                                                    bitmap = bitmap ?: WebtoonStripCache.load(
                                                        file, top, bottom, geometry.width, displayWidth, image.revision,
                                                    )
                                                    decoded = true
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    decodeFailed("Could not decode this page. Retry manually or use another release.")
                                                }
                                            }
                                            bitmap?.let {
                                                Image(
                                                    it.asImageBitmap(),
                                                    "${release.label}, page ${page + 1}, part ${strip + 1} of ${image.strips}",
                                                    Modifier.fillMaxSize(),
                                                    contentScale = ContentScale.FillBounds,
                                                )
                                            }
                                        }
                                    }
                                    if (decoded && !loading) DisposableEffect(image, strip, displayWidth) {
                                        val itemKey = "$imageKey|$strip"
                                        decodedItems[itemKey] = image
                                        onDispose { if (decodedItems[itemKey] === image) decodedItems.remove(itemKey) }
                                    }
                                    if (!decoded && failure == null)
                                        CircularProgressIndicator(
                                            Modifier.size(24.dp).align(Alignment.Center),
                                            strokeWidth = 2.dp,
                                        )
                                    if (failure != null && !decoded)
                                        Column(
                                            Modifier.align(Alignment.Center),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            Text(connectionMessage(failure), color = Color.White)
                                            if (requiresSourceAction(failure))
                                                VerifySourceButton(vm, sourceKey(release.mangaId))
                                            else
                                                Button(onClick = {
                                                    vm.resetPageRetries(release, page)
                                                    reloadPage(imageKey, release, page, repair = true)
                                                }) {
                                                    Text(if (countdown > 0) "Retry image · ${countdown}s" else "Retry image")
                                                }
                                        }
                                }
                            }
                        }
                }
            }
            item(key = "end-${tail.id}") {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (settings.continuousChapters && next != null) {
                        val gap = ReaderContinuity.gap(tail, next)
                        if (settings.gapWarnings && gap != null && next.id !in allowedGaps) {
                            Text(gap, color = Color.LightGray)
                            Button(onClick = { allowedGaps.add(next.id); nextAttempt++ }) { Text("Continue across gap") }
                        } else Text(
                            nextError?.let(::connectionMessage) ?: "Loading ${next.label}…",
                            color = Color.LightGray,
                        )
                        if (nextLoading) CircularProgressIndicator(Modifier.padding(12.dp))
                        if (requiresSourceAction(nextError))
                            VerifySourceButton(vm, sourceKey(next.mangaId))
                        if (nextError != null) {
                            if (nextCountdown > 0)
                                Text("Retrying in ${nextCountdown}s", color = Color.LightGray)
                            Button(
                                onClick = {
                                    vm.resetChapterRetries(next)
                                    nextAttempt++
                                }
                            ) {
                                Text("Retry next chapter")
                            }
                        }
                    } else {
                        Text(
                            if (next == null) "End of available chapters" else "End of chapter",
                            color = Color.White,
                            style = MaterialTheme.typography.titleLarge,
                        )
                        Button(onClick = {
                            flushCheckpoint()
                            if (next == null) vm.startReading(true) else vm.finishChapter()
                        }) {
                            Text(if (next == null) "Read again" else "Continue to next chapter")
                        }
                    }
                }
            }
        }
        if (!initialized) CircularProgressIndicator(Modifier.align(Alignment.Center))
        if (zoom > 1.01f) TextButton(onClick = { zoom = 1f; pan = Offset.Zero },
            modifier = Modifier.align(Alignment.TopEnd).background(Color.Black.copy(alpha = 0.9f))) {
            Text("Reset zoom", color = Color.White)
        }
    }
}
