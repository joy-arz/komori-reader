@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package app.komori.ui

import android.Manifest
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import app.komori.domain.ReaderTapZones
import app.komori.data.SavedImages
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.komori.domain.ReaderContinuity
import app.komori.domain.ReadingMode
import app.komori.domain.Release
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView

private data class ReaderSaveTarget(val chapter: Release, val page: Int)

@Suppress("DEPRECATION")
@Composable
fun ReaderScreen(vm: ReaderViewModel, chapter: Release) {
    val page by vm.readerPage.collectAsStateWithLifecycle()
    val count by vm.pageCount.collectAsStateWithLifecycle()
    val frame by vm.readerFrame.collectAsStateWithLifecycle()
    val session by vm.readerSession.collectAsStateWithLifecycle()
    val rendered = frame?.takeIf { it.session == session && it.releaseId == chapter.id && it.page == page }
    val error by vm.readerError.collectAsStateWithLifecycle()
    val retryAllowed by vm.readerRetryAllowed.collectAsStateWithLifecycle()
    val retryAt by vm.readerRetryAt.collectAsStateWithLifecycle()
    val sourceAction by vm.readerSourceAction.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val preferences by vm.preferences.collectAsStateWithLifecycle()
    val ready by vm.readerReady.collectAsStateWithLifecycle()
    val windowStart by vm.readerWindowStart.collectAsStateWithLifecycle()
    val refreshing by vm.refreshingReader.collectAsStateWithLifecycle()
    val retryCountdown =
        key(chapter.id, page) {
            imageRetryCountdown(error != null && retryAllowed, settings.retrySeconds, retryAt) {
                vm.retryPage(manual = false)
            }
        }
    val override = preferences.find { it.mangaId == chapter.mangaId }?.readerMode.orEmpty()
    val mode = ReadingMode.resolve(override, settings.webtoon, settings.rtl)
    var viewportBounds by remember { mutableStateOf<Rect?>(null) }
    var controls by rememberSaveable { mutableStateOf(false) }
    var options by rememberSaveable { mutableStateOf(false) }
    var jump by rememberSaveable { mutableStateOf(false) }
    var saveTarget by remember { mutableStateOf<ReaderSaveTarget?>(null) }
    var pendingPermissionTarget by remember { mutableStateOf<ReaderSaveTarget?>(null) }
    val savingImage by vm.savingImage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val storagePermission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val granted = !SavedImages.needsLegacyPermission(context)
            val target = pendingPermissionTarget
            pendingPermissionTarget = null
            if (granted && target != null) saveTarget = target
            else if (!granted)
                vm.notice.value =
                    "Allow storage access to save images to Pictures/${SavedImages.ALBUM}."
        }
    fun requestImageSave(target: ReaderSaveTarget) {
        if (SavedImages.needsLegacyPermission(context)) {
            pendingPermissionTarget = target
            storagePermission.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
        } else saveTarget = target
    }
    val gapTarget by vm.readerGapTarget.collectAsStateWithLifecycle()
    val view = LocalView.current
    val window = (view.context as? Activity)?.window
    val progressLabel = if (ready && count > 0) "${page + 1} / $count" else "—"
    LaunchedEffect(mode, ready, session) {
        if (ready && mode != ReadingMode.WEBTOON) vm.page(vm.readerPage.value)
    }
    DisposableEffect(window, controls) {
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val decor = window?.decorView
        val legacyMask = android.view.View.SYSTEM_UI_FLAG_IMMERSIVE or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val legacyBefore = decor?.systemUiVisibility?.and(legacyMask) ?: 0
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        // Android 11 loses controller behavior after LayoutParams changes such as reader brightness.
        if (android.os.Build.VERSION.SDK_INT == 30 && decor != null) {
            decor.systemUiVisibility = (decor.systemUiVisibility and android.view.View.SYSTEM_UI_FLAG_IMMERSIVE.inv()) or
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
        if (controls) controller?.show(WindowInsetsCompat.Type.systemBars())
        else controller?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller?.show(WindowInsetsCompat.Type.systemBars())
            if (android.os.Build.VERSION.SDK_INT == 30 && decor != null) {
                decor.systemUiVisibility = (decor.systemUiVisibility and legacyMask.inv()) or legacyBefore
            }
        }
    }
    DisposableEffect(settings.keepScreenOn) {
        val before = view.keepScreenOn
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = before }
    }
    BackHandler { vm.closeReader() }
    fun navigate(delta: Int) = vm.navigateReader(delta)
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().onGloballyPositioned { viewportBounds = it.boundsInWindow() }.semantics {
        contentDescription = "Reading area"
        customActions = listOf(
            CustomAccessibilityAction(if (controls) "Hide reader controls" else "Show reader controls") {
                controls = !controls
                true
            },
            CustomAccessibilityAction("Save current page image") {
                requestImageSave(ReaderSaveTarget(chapter, page))
                true
            },
        )
    }) {
        Column(Modifier.fillMaxSize()) {
            if (controls)
                ReaderHeader(
                    title = chapter.label,
                    group = chapter.groupNames,
                    refreshing = refreshing || !ready && error == null,
                    onClose = vm::closeReader,
                    onRefresh = vm::refreshReader,
                    onSettings = { options = true },
                )
            val start = windowStart?.takeIf { it.session == session }
            if (mode == ReadingMode.WEBTOON && ready && start != null) {
                key(session) {
                    WebtoonReader(vm, start.chapter, Modifier.weight(1f).graphicsLayer(alpha = 1f - settings.dim / 100f), onTap = { controls = !controls }, controlBounds = { viewportBounds },
                        onLongPressPage = { release, page -> requestImageSave(ReaderSaveTarget(release, page)) })
                }
            } else
                Box(
                    Modifier.weight(1f).fillMaxWidth().then(
                        if (rendered == null || error != null) Modifier.readerCenterTap({ viewportBounds }, onTap = { controls = !controls })
                        else Modifier
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (error != null)
                        Column(
                            Modifier.padding(ShelfSpacing.Section),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(error!!)
                            if (sourceAction)
                                VerifySourceButton(vm, app.komori.data.sourceKey(chapter.mangaId))
                            if (retryCountdown > 0) Text("Retrying this page in ${retryCountdown}s")
                            Button(
                                onClick = { vm.retryPage() },
                                modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                            ) { Text("Retry") }
                            if (ready && count > 0 && page == count - 1)
                                TextButton(onClick = { vm.finishChapter() }) { Text("Skip without marking read") }
                        }
                    else if (!ready) Text("Loading chapter…")
                    else if (rendered == null) CircularProgressIndicator()
                    else {
                        key(rendered) {
                            val renderFile = rendered.file
                            val active = remember { java.util.concurrent.atomic.AtomicBoolean(true) }
                            DisposableEffect(rendered) { onDispose { active.set(false) } }
                            fun currentImage() = active.get() && vm.readerSession.value == session &&
                                vm.readerPage.value == page && vm.readerFrame.value === rendered
                            fun reportRendered() {
                                if (currentImage()) vm.completeRenderedPage(rendered, active::get)
                            }
                            fun reportFailure(message: String) {
                                if (!currentImage()) return
                                vm.readerRetryAllowed.value = false
                                vm.readerSourceAction.value = false
                                vm.readerRetryAt.value = 0L
                                vm.readerError.value = message
                            }
                            val animated by produceState<Boolean?>(null, renderFile) {
                                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    app.komori.data.ImageFormats.info(renderFile)?.canAnimate == true
                                }
                            }
                            if (animated == null) CircularProgressIndicator()
                            else if (animated == true) AndroidView(
                                factory = { context -> AnimatedReaderView(context).apply {
                                    load(renderFile,
                                        success = ::reportRendered,
                                        error = {
                                            reportFailure("Could not decode this animation. Retry this page.")
                                        },
                                    )
                                } },
                                update = { image ->
                                    image.onReaderTap = { x, y ->
                                        val delta = mode.tapDelta(x)
                                        if (delta != null) navigate(delta)
                                        else {
                                            val viewport = viewportBounds
                                            val origin = IntArray(2)
                                            image.getLocationInWindow(origin)
                                            val screenX = viewport?.takeIf { it.width > 0f }?.let { (origin[0] + x * image.width - it.left) / it.width } ?: x
                                            val screenY = viewport?.takeIf { it.height > 0f }?.let { (origin[1] + y * image.height - it.top) / it.height } ?: y
                                            if (ReaderTapZones.isControlTap(screenX, screenY)) controls = !controls
                                        }
                                    }
                                    image.onReaderSwipe = { navigate(mode.swipeDelta(it)) }
                                    image.onReaderLongPress = { _, _ ->
                                        requestImageSave(ReaderSaveTarget(chapter, page))
                                    }
                                }, modifier = Modifier.fillMaxSize().clipToBounds().graphicsLayer(alpha = 1f - settings.dim / 100f),
                                onReset = null, onRelease = { it.release() },
                            ) else {
                                var resetZoom by remember { mutableStateOf<(() -> Unit)?>(null) }
                                AndroidView(
                                    factory = { context ->
                                        ReaderImageView(context).apply {
                                            setMinimumScaleType(SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE)
                                            setMaxScale(5f)
                                            showPage(
                                                renderFile,
                                                onRendered = ::reportRendered,
                                                onBaseFailure = {
                                                    reportFailure("Could not decode this page. Retry or use another release.")
                                                },
                                                onDetailFailure = {
                                                    if (currentImage()) resetZoom = {
                                                        resetScaleAndCenter()
                                                        resetZoom = null
                                                    }
                                                },
                                            )
                                        }
                                    },
                                    update = { image ->
                                        image.onReaderTap = { x, y ->
                                            val delta = mode.tapDelta(x)
                                            if (delta != null) navigate(delta)
                                            else {
                                                val viewport = viewportBounds
                                                val origin = IntArray(2)
                                                image.getLocationInWindow(origin)
                                                val screenX = viewport?.takeIf { it.width > 0f }?.let { (origin[0] + x * image.width - it.left) / it.width } ?: x
                                                val screenY = viewport?.takeIf { it.height > 0f }?.let { (origin[1] + y * image.height - it.top) / it.height } ?: y
                                                if (ReaderTapZones.isControlTap(screenX, screenY)) controls = !controls
                                            }
                                        }
                                        image.onReaderSwipe = { navigate(mode.swipeDelta(it)) }
                                        image.onReaderLongPress = { _, _ ->
                                            requestImageSave(ReaderSaveTarget(chapter, page))
                                        }
                                    },
                                    modifier = Modifier.fillMaxSize().clipToBounds().graphicsLayer(alpha = 1f - settings.dim / 100f),
                                    onReset = null,
                                    onRelease = { it.setOnImageEventListener(null); it.recycle() },
                                )
                                resetZoom?.let { reset ->
                                    TextButton(
                                        onClick = reset,
                                        modifier = Modifier.align(Alignment.TopEnd).background(Color.Black.copy(alpha = .9f)),
                                    ) { Text("Zoom detail unavailable · Reset zoom", color = Color.White) }
                                }
                            }
                        }
                    }
                }
            if (controls) {
                ReaderFooter(
                    mode = mode,
                    progress = progressLabel,
                    onSettings = { options = true },
                    onJump = { jump = true },
                    onHide = { controls = false },
                ) {
                    if (mode != ReadingMode.WEBTOON) {
                        val endOfTitle = page + 1 >= count && vm.nextChapter(chapter) == null
                        ReaderPageNavigation(
                            rtl = mode == ReadingMode.RTL,
                            previousEnabled = (page > 0 || vm.previousChapter(chapter) != null) && rendered != null,
                            nextEnabled = rendered != null,
                            nextLabel = if (endOfTitle) "Read again" else if (page + 1 < count) "Next page" else "Next chapter",
                            onPrevious = { navigate(-1) },
                            onNext = { if (endOfTitle) vm.startReading(true) else navigate(1) },
                        )
                    }
                }
            }
        }
        if (!controls)
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(ShelfSpacing.Medium),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    progressLabel,
                    Modifier.padding(horizontal = ShelfSpacing.Medium, vertical = ShelfSpacing.Tight),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
    }
    saveTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!savingImage) saveTarget = null },
            title = { Text("Save image") },
            text = {
                Text(
                    "Save page ${target.page + 1} from ${target.chapter.label} to Pictures/${SavedImages.ALBUM}? " +
                        "The original page image is copied; chapter downloads are not changed."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !savingImage,
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                    onClick = {
                        val selected = target
                        saveTarget = null
                        vm.savePageImage(selected.chapter, selected.page)
                    },
                ) { Text(if (savingImage) "Saving…" else "Save Image") }
            },
            dismissButton = {
                TextButton(
                    enabled = !savingImage,
                    onClick = { saveTarget = null },
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                ) {
                    Text("Cancel")
                }
            },
        )
    }
    gapTarget?.let { next ->
        AlertDialog(
            onDismissRequest = { vm.readerGapTarget.value = null },
            title = { Text("Chapter gap") },
            text = { Text(ReaderContinuity.gap(chapter, next).orEmpty()) },
            confirmButton = {
                TextButton(
                    onClick = { vm.readerGapTarget.value = null; vm.finishChapter(allowGap = true) },
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                ) { Text("Continue") }
            },
            dismissButton = {
                TextButton(
                    onClick = { vm.readerGapTarget.value = null },
                    modifier = Modifier.heightIn(min = ShelfSpacing.Target),
                ) { Text("Stay here") }
            },
        )
    }
    if (jump) ReaderJumpDialog(vm, chapter, page, count) { jump = false }
    if (options)
        ModalBottomSheet(
            onDismissRequest = { options = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = ShelfSpacing.Section)
                    .padding(bottom = ShelfSpacing.Section)
            ) {
                Text("Reading mode", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (mode == ReadingMode.WEBTOON) "Scroll to read. Pinch to zoom, or tap the center to show controls."
                    else "Swipe or tap the edges to turn pages. Pinch to zoom, or tap the center to show controls.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "Saved for this title. Other titles keep their own settings.",
                    Modifier.padding(top = ShelfSpacing.Tight, bottom = ShelfSpacing.Small),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                val choices =
                    listOf("" to "Use app default") + ReadingMode.entries.map { it.key to it.label }
                Column(Modifier.selectableGroup()) {
                    choices.forEach { (key, label) ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .selectable(
                                    selected = override == key,
                                    role = Role.RadioButton,
                                    onClick = { vm.titleReaderMode(key) },
                                )
                                .heightIn(min = ShelfSpacing.Target)
                                .padding(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Tight),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Medium),
                        ) {
                            RadioButton(override == key, onClick = null)
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = ShelfSpacing.Medium))
                ReaderTools(vm, settings)
                HorizontalDivider(Modifier.padding(vertical = ShelfSpacing.Medium))
                Text(
                    "Tap the middle of the screen to show or hide controls. Paged mode: use edges or swipes to turn pages; pinch to zoom and drag to pan. Webtoon: scroll to read and pinch to zoom.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Button(
                    onClick = { options = false },
                    modifier = Modifier.align(Alignment.End).padding(top = ShelfSpacing.Gutter)
                        .heightIn(min = ShelfSpacing.Target),
                ) {
                    Text("Done")
                }
            }
        }
}

@Composable
private fun ReaderHeader(
    title: String,
    group: String,
    refreshing: Boolean,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onSettings: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.padding(horizontal = ShelfSpacing.Tight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClose, Modifier.size(ShelfSpacing.Target)) {
                Icon(KomoriIcons.ArrowBack, "Close reader", Modifier.size(ShelfSpacing.Icon))
            }
            Column(Modifier.weight(1f).padding(horizontal = ShelfSpacing.Tight, vertical = ShelfSpacing.Small)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (group.isNotBlank())
                    Text(
                        group,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
            }
            IconButton(
                onClick = onRefresh,
                enabled = !refreshing,
                modifier = Modifier.size(ShelfSpacing.Target).semantics {
                    contentDescription = if (refreshing) "Refresh reading in progress" else "Refresh reading"
                },
            ) {
                if (refreshing) CircularProgressIndicator(Modifier.size(ShelfSpacing.Icon), strokeWidth = 2.dp)
                else Icon(KomoriIcons.Refresh, null, Modifier.size(ShelfSpacing.Icon))
            }
            IconButton(onSettings, Modifier.size(ShelfSpacing.Target)) {
                Icon(KomoriIcons.Tune, "Reader settings", Modifier.size(ShelfSpacing.Icon))
            }
        }
    }
}

@Composable
private fun ReaderFooter(
    mode: ReadingMode,
    progress: String,
    onSettings: () -> Unit,
    onJump: () -> Unit,
    onHide: () -> Unit,
    navigation: @Composable () -> Unit,
) {
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = ShelfSpacing.Small, end = ShelfSpacing.Tight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Tight),
            ) {
                TextButton(
                    onClick = onSettings,
                    modifier = Modifier.weight(1f).heightIn(min = ShelfSpacing.Target),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                    contentPadding = PaddingValues(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Tight),
                ) {
                    Text(mode.label, textAlign = TextAlign.Center)
                }
                Box(
                    Modifier.weight(1f)
                        .clip(MaterialTheme.shapes.small)
                        .clickable(role = Role.Button, onClickLabel = "Go to chapter / page", onClick = onJump)
                        .heightIn(min = ShelfSpacing.Target)
                        .padding(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Tight),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(progress, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
                        Text(
                            "Go to chapter / page",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                IconButton(onHide, Modifier.size(ShelfSpacing.Target)) {
                    Icon(KomoriIcons.Close, "Hide controls", Modifier.size(ShelfSpacing.Icon))
                }
            }
            navigation()
        }
    }
}

@Composable
private fun ReaderPageNavigation(
    rtl: Boolean,
    previousEnabled: Boolean,
    nextEnabled: Boolean,
    nextLabel: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(
            start = ShelfSpacing.Medium, end = ShelfSpacing.Medium, bottom = ShelfSpacing.Small,
        ),
        horizontalArrangement = Arrangement.spacedBy(ShelfSpacing.Small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val button = Modifier.weight(1f).heightIn(min = ShelfSpacing.Target)
        val padding = PaddingValues(horizontal = ShelfSpacing.Small, vertical = ShelfSpacing.Small)
        val previous: @Composable () -> Unit = {
            TextButton(onPrevious, button, enabled = previousEnabled, contentPadding = padding) {
                Text("Previous", textAlign = TextAlign.Center)
            }
        }
        val next: @Composable () -> Unit = {
            FilledTonalButton(onNext, button, enabled = nextEnabled, contentPadding = padding) {
                Text(nextLabel, textAlign = TextAlign.Center)
            }
        }
        if (rtl) {
            next()
            previous()
        } else {
            previous()
            next()
        }
    }
}

@ShelfPreview
@Composable
private fun ReaderChromePreview() = ShelfPreviewTheme {
    // The reader uses Night even when the rest of the app is in Day.
    MaterialTheme(colorScheme = Night) {
        Column(Modifier.fillMaxWidth().background(Color.Black)) {
            ReaderHeader(
                title = "Chapter 108: The road home",
                group = "An especially long release group name",
                refreshing = false,
                onClose = {},
                onRefresh = {},
                onSettings = {},
            )
            Spacer(Modifier.height(ShelfSpacing.Target))
            ReaderFooter(ReadingMode.RTL, "108 / 108", onSettings = {}, onJump = {}, onHide = {}) {
                ReaderPageNavigation(
                    rtl = true,
                    previousEnabled = true,
                    nextEnabled = true,
                    nextLabel = "Next chapter",
                    onPrevious = {},
                    onNext = {},
                )
            }
        }
    }
}
