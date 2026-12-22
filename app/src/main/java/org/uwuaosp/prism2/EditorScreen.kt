/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.uwuaosp.prism2

import android.graphics.Color as AndroidColor
import android.graphics.Rect
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.uwuaosp.prism2.EditorCanvas.Tool
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun PrismTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val scheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    MaterialExpressiveTheme(colorScheme = scheme, content = content)
}

@Composable
internal fun EditorScreen(
    state: EditorState,
    canvas: EditorCanvas,
    sheetStyle: LauncherSheetStyle,
    sheetBoundsChanged: (Rect) -> Unit,
    dismissHome: () -> Unit,
    confirmEditorDismiss: () -> Boolean,
    pick: () -> Unit,
    setWorkspace: (Tool?) -> Unit,
    undo: () -> Unit,
    redo: () -> Unit,
    save: () -> Unit,
    saveAndShare: () -> Unit,
    close: () -> Unit,
    dismissClose: () -> Unit,
    discard: () -> Unit,
    recognize: () -> Unit,
    copyAllOcr: () -> Unit,
    changeText: (String) -> Unit,
    finishText: () -> Unit,
    share: (Uri) -> Unit,
    dismissMessage: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val launcherFill = (sheetStyle.blurColor ?: sheetStyle.fallbackColor)?.let(::Color)
        ?: colors.surfaceContainer
    val themeTint = lerp(launcherFill.copy(alpha = 1f), colors.primaryContainer, .5f)
    val motion = MaterialTheme.motionScheme
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val message = state.message
    val savedUri = state.savedUri
    LaunchedEffect(message, savedUri) {
        if (message != null) {
            val result = snackbar.showSnackbar(
                context.getString(message),
                actionLabel = savedUri?.let { context.getString(R.string.share) },
                duration = SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && savedUri != null) share(savedUri)
            dismissMessage()
        }
    }
    BackHandler(state.hasImage && !state.confirmClose) {
        if (state.workspace == Tool.OCR && canvas.clearOcrSelection()) return@BackHandler
        if (state.workspace != null) setWorkspace(null) else close()
    }

    if (!state.hasImage) {
        HomeSheet(
            state.loading, themeTint.copy(alpha = .60f),
            dismissHome, pick, snackbar, sheetBoundsChanged,
        )
        return
    }

    val accent = state.imageTint?.let { Color(ImageTint.harmonize(it, themeTint.toArgb())) }
    val editorTint by animateColorAsState(
        targetValue = (accent?.let { lerp(themeTint, it, .55f) } ?: themeTint).copy(alpha = .52f),
        animationSpec = motion.defaultEffectsSpec(),
        label = "photo backdrop tint",
    )
    val direction = LocalLayoutDirection.current
    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = WindowInsets.safeDrawing,
    ) { insets ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(
                start = insets.calculateStartPadding(direction),
                top = insets.calculateTopPadding() + 8.dp,
                end = insets.calculateEndPadding(direction),
            ),
        ) {
        val sheetDrag = remember { SheetDragState(1f) }
        val anchors = sheetAnchors(maxHeight.value, 240f)
        val heightPx = with(LocalDensity.current) { maxHeight.toPx() }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .height(maxHeight * if (state.textInput != null) 1f else sheetDrag.fraction)
                .reportSheetBounds(sheetBoundsChanged)
                .clip(SheetShape).background(editorTint)
                .padding(bottom = insets.calculateBottomPadding()).consumeWindowInsets(insets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
                PrismSheetHandle(sheetDrag, anchors, heightPx, confirmEditorDismiss, dismissHome)
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    AndroidView(
                        factory = { canvas },
                        modifier = Modifier.fillMaxSize(),
                        update = {
                            it.highlightColor = colors.primaryContainer.toArgb()
                            it.selectionColor = colors.primary.toArgb()
                            it.stickerActionColor = colors.onPrimary.toArgb()
                            it.overlayColor = colors.scrim.copy(alpha = .58f).toArgb()
                            it.invalidate()
                        },
                    )
                    if (state.workspace == Tool.OCR && state.recognition == Recognition.RUNNING) {
                        val description = stringResource(R.string.recognizing)
                        ContainedLoadingIndicator(
                            Modifier.align(Alignment.Center).semantics { contentDescription = description },
                        )
                    }
                    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
                }
                AnimatedContent(
                    targetState = state.workspace,
                    transitionSpec = {
                        (fadeIn(motion.fastEffectsSpec()) + scaleIn(
                            initialScale = 0.94f, animationSpec = motion.fastSpatialSpec(),
                        ) togetherWith fadeOut(motion.fastEffectsSpec()) + scaleOut(
                            targetScale = 0.94f, animationSpec = motion.fastEffectsSpec(),
                        )).using(SizeTransform { _, _ -> motion.defaultSpatialSpec() })
                    },
                    label = "editor workspace",
                    contentAlignment = Alignment.BottomCenter,
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                ) { workspace ->
                    if (workspace == null) {
                        EditorActions(state, undo, redo, save, saveAndShare) { setWorkspace(it) }
                    } else if (workspace == Tool.PEN || workspace == Tool.HIGHLIGHTER) {
                        Surface(
                            color = colors.surfaceContainer,
                            shape = RoundedCornerShape(28.dp),
                            tonalElevation = 2.dp,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                PenOptionsBar(canvas, workspace == Tool.HIGHLIGHTER)
                                Row(
                                    Modifier.fillMaxWidth().height(56.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WorkspaceBack { setWorkspace(null) }
                                    Text(
                                        stringResource(tools.first { it.tool == workspace }.label),
                                        style = MaterialTheme.typography.titleMedium,
                                        modifier = Modifier.weight(1f).padding(start = 6.dp),
                                        maxLines = 1,
                                    )
                                    ActionIcon(R.drawable.ic_undo, R.string.undo, undo, state.canUndo)
                                    ActionIcon(R.drawable.ic_redo, R.string.redo, redo, state.canRedo)
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (workspace == Tool.TEXT) {
                                if (state.textInput != null) {
                                    StickerTextInput(state.textInput, changeText, finishText)
                                } else {
                                    Surface(
                                        color = colors.surfaceContainer,
                                        shape = CircleShape,
                                        tonalElevation = 2.dp,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        TextSizeBar(canvas, state.textSelectionRevision, state.canUndo, undo)
                                    }
                                }
                            }
                            Surface(
                                color = colors.surfaceContainer,
                                shape = CircleShape,
                                tonalElevation = 2.dp,
                                modifier = Modifier.fillMaxWidth().height(64.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxSize().padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    WorkspaceBack { setWorkspace(null) }
                                    if (workspace != Tool.TEXT) {
                                        val titleRes = when {
                                            workspace != Tool.OCR -> tools.first { it.tool == workspace }.label
                                            state.recognition == Recognition.RUNNING -> R.string.recognizing
                                            state.recognition == Recognition.DONE && state.lines.isEmpty() -> R.string.ocr_empty
                                            state.recognition == Recognition.FAILED -> R.string.ocr_failed
                                            else -> R.string.ocr_title
                                        }
                                        Text(
                                            stringResource(titleRes),
                                            style = MaterialTheme.typography.titleMedium,
                                            modifier = Modifier.weight(1f).padding(start = 6.dp),
                                            maxLines = 1,
                                        )
                                    }
                                    if (workspace == Tool.TEXT) {
                                        Box(
                                            Modifier.weight(1f),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            TextColorPalette(canvas, state.textSelectionRevision)
                                        }
                                        ActionIcon(
                                            R.drawable.ic_add, R.string.text_tool, canvas::newSticker,
                                            enabled = state.textInput == null,
                                        )
                                    }
                                    if (workspace == Tool.OCR) {
                                        if (state.lines.isNotEmpty()) {
                                            FilledTonalButton(
                                                onClick = copyAllOcr,
                                                shapes = ButtonDefaults.shapes(),
                                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                            ) {
                                                Text(stringResource(R.string.copy_all))
                                            }
                                        } else if (state.recognition != Recognition.RUNNING) {
                                            FilledTonalButton(
                                                onClick = recognize,
                                                shapes = ButtonDefaults.shapes(),
                                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                            ) {
                                                Text(stringResource(R.string.recognize))
                                            }
                                        }
                                    }
                                    if (workspace == Tool.CROP) {
                                        CropRotateGroup(
                                            onLeft = { canvas.rotateCrop(-1) },
                                            onRight = { canvas.rotateCrop(1) },
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Button(
                                            onClick = {
                                                canvas.applyCrop()
                                                setWorkspace(null)
                                            },
                                            shapes = ButtonDefaults.shapes(),
                                            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                                        ) {
                                            Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(stringResource(R.string.apply_crop))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
        }
        }
    }

    if (state.confirmClose) AlertDialog(
        onDismissRequest = dismissClose,
        title = { Text(stringResource(R.string.discard_title)) },
        text = { Text(stringResource(R.string.discard_message)) },
        confirmButton = {
            TextButton(
                onClick = discard,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
            ) {
                Text(stringResource(R.string.discard))
            }
        },
        dismissButton = {
            TextButton(onClick = dismissClose, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

private val SheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

private fun Modifier.reportSheetBounds(report: (Rect) -> Unit) = onGloballyPositioned {
    val bounds = it.boundsInWindow()
    report(Rect(
        bounds.left.roundToInt(), bounds.top.roundToInt(),
        bounds.right.roundToInt(), bounds.bottom.roundToInt(),
    ))
}

private class SheetDragState(initial: Float) {
    var fraction by mutableFloatStateOf(initial)
    var settled = initial
    var settle: Job? = null
}

private fun sheetAnchors(heightDp: Float, minimumDp: Float): List<Float> {
    val compact = (minimumDp / heightDp.coerceAtLeast(1f)).coerceIn(.33f, .76f)
    return listOf(0f, compact, maxOf(.65f, compact + .12f), 1f)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrismSheetHandle(
    state: SheetDragState,
    anchors: List<Float>,
    heightPx: Float,
    allowDismiss: () -> Boolean = { true },
    dismiss: () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val scope = rememberCoroutineScope()
    val currentDismiss by rememberUpdatedState(dismiss)
    val currentAllowDismiss by rememberUpdatedState(allowDismiss)
    val dismissLabel = stringResource(R.string.close)
    val expandLabel = stringResource(R.string.expand_sheet)
    val collapseLabel = stringResource(R.string.collapse_sheet)
    val fling = with(LocalDensity.current) { 600.dp.toPx() }
    val dragHeight = heightPx.coerceAtLeast(1f)
    fun settleAt(target: Float, velocity: Float = 0f) {
        state.settle?.cancel()
        state.settle = scope.launch {
            val needsConfirmation = target == 0f && !currentAllowDismiss()
            val destination = if (needsConfirmation) state.settled else target
            animate(
                state.fraction, destination, if (needsConfirmation) 0f else velocity,
                motion.defaultSpatialSpec(),
            ) { value, _ ->
                state.fraction = value.coerceIn(0f, 1f)
            }
            state.fraction = destination
            // Leave the sheet at zero until the Activity actually exits.
            if (destination == 0f) currentDismiss() else state.settled = destination
        }
    }
    Box(
        Modifier.size(width = 88.dp, height = 48.dp)
            .draggable(
                state = rememberDraggableState { delta ->
                    state.fraction = (state.fraction - delta / dragHeight).coerceIn(0f, 1f)
                },
                orientation = Orientation.Vertical,
                onDragStarted = { state.settle?.cancel() },
                onDragStopped = { velocity ->
                    val target = when {
                        velocity >= fling -> anchors.lastOrNull { it < state.fraction } ?: 0f
                        velocity <= -fling -> anchors.firstOrNull { it > state.fraction } ?: 1f
                        else -> anchors.minBy { kotlin.math.abs(it - state.fraction) }
                    }
                    settleAt(target, -velocity / dragHeight)
                },
            )
            .semantics {
                customActions = buildList {
                    anchors.firstOrNull { it > state.settled }?.let { higher ->
                        add(CustomAccessibilityAction(expandLabel) { settleAt(higher); true })
                    }
                    anchors.lastOrNull { it != 0f && it < state.settled }?.let { lower ->
                        add(CustomAccessibilityAction(collapseLabel) { settleAt(lower); true })
                    }
                    add(CustomAccessibilityAction(dismissLabel) { settleAt(0f); true })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        BottomSheetDefaults.DragHandle()
    }
}

@Composable
private fun HomeSheet(
    loading: Boolean,
    fill: Color,
    dismiss: () -> Unit,
    pick: () -> Unit,
    snackbar: SnackbarHostState,
    sheetBoundsChanged: (Rect) -> Unit,
) {
    val dismissLabel = stringResource(R.string.close)
    BoxWithConstraints(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        val anchors = sheetAnchors(maxHeight.value, 152f)
        val sheetDrag = remember { SheetDragState(anchors[1]) }
        val heightPx = with(LocalDensity.current) { maxHeight.toPx() }
        Box(
            Modifier.matchParentSize()
                .clickable(interactionSource = null, indication = null, onClickLabel = dismissLabel, onClick = dismiss),
        )
        Surface(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth()
                .height(maxHeight * sheetDrag.fraction).reportSheetBounds(sheetBoundsChanged),
            shape = SheetShape,
            color = fill,
        ) {
            Column(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                )),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PrismSheetHandle(sheetDrag, anchors, heightPx, dismiss = dismiss)
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Button(onClick = pick, enabled = !loading) {
                        Icon(painterResource(R.drawable.ic_add_photo_alternate), null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (loading) R.string.opening else R.string.choose_image))
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        SnackbarHost(snackbar, Modifier.navigationBarsPadding())
    }
}

@Composable
private fun EditorActions(
    state: EditorState,
    undo: () -> Unit,
    redo: () -> Unit,
    save: () -> Unit,
    saveAndShare: () -> Unit,
    select: (Tool) -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val actions = buildList {
            add(DockAction(R.drawable.ic_scan_text, R.string.mode_ocr, { select(Tool.OCR) }))
            for ((tool, icon, name) in tools) add(DockAction(icon, name, { select(tool) }))
            add(DockAction(R.drawable.ic_undo, R.string.undo, undo, state.canUndo))
            add(DockAction(R.drawable.ic_redo, R.string.redo, redo, state.canRedo))
            add(DockAction(R.drawable.ic_share, R.string.save_and_share, saveAndShare, !state.saving))
        }
        // Reserve 56dp for paired FAB + 8dp gap + 16dp toolbar horizontal padding.
        val available = (maxWidth.value - 80f).coerceAtLeast(48f)
        val slots = (available / 48f).toInt().coerceAtLeast(1)
        val shown = if (slots >= actions.size) actions.size else (slots - 1).coerceAtLeast(1)

        HorizontalFloatingToolbar(
            expanded = true,
            colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
            floatingActionButton = {
                FloatingToolbarDefaults.StandardFloatingActionButton(
                    onClick = { if (!state.saving) save() },
                ) {
                    if (state.saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                        )
                    } else {
                        Icon(
                            painterResource(R.drawable.ic_check),
                            stringResource(R.string.save),
                        )
                    }
                }
            },
        ) {
            for (action in actions.take(shown)) {
                ActionIcon(action.icon, action.label, action.click, action.enabled)
            }
            if (shown < actions.size) DockOverflow(actions.drop(shown))
        }
    }
}

private data class DockAction(
    @param:DrawableRes val icon: Int,
    @param:StringRes val label: Int,
    val click: () -> Unit,
    val enabled: Boolean = true,
)

@Composable
private fun DockOverflow(actions: List<DockAction>) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        ActionIcon(R.drawable.ic_more_vert, R.string.more_tools, { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (action in actions) {
                DropdownMenuItem(
                    text = { Text(stringResource(action.label)) },
                    leadingIcon = { Icon(painterResource(action.icon), null) },
                    enabled = action.enabled,
                    onClick = { expanded = false; action.click() },
                )
            }
        }
    }
}

private data class ToolIcon(
    val tool: Tool,
    @param:DrawableRes val icon: Int,
    @param:StringRes val label: Int,
)

private val tools = listOf(
    ToolIcon(Tool.CROP, R.drawable.ic_crop, R.string.crop),
    ToolIcon(Tool.PEN, R.drawable.ic_brush, R.string.regular_pen),
    ToolIcon(Tool.HIGHLIGHTER, R.drawable.ic_ink_highlighter, R.string.highlighter),
    ToolIcon(Tool.TEXT, R.drawable.ic_title, R.string.text_tool),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CropRotateGroup(onLeft: () -> Unit, onRight: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val leadingShape = RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp, topEnd = 6.dp, bottomEnd = 6.dp)
    val trailingShape = RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp, topEnd = 24.dp, bottomEnd = 24.dp)
    val pressedShape = RoundedCornerShape(12.dp)
    val buttonColors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = colors.surfaceContainerHighest,
        contentColor = colors.onSurface,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        val leftLabel = stringResource(R.string.rotate_left)
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text(leftLabel) } },
            state = rememberTooltipState(),
        ) {
            FilledTonalIconButton(
                onClick = onLeft,
                shapes = IconButtonDefaults.shapes(shape = leadingShape, pressedShape = pressedShape),
                colors = buttonColors,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_rotate_left), leftLabel)
            }
        }
        val rightLabel = stringResource(R.string.rotate_right)
        TooltipBox(
            positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
            tooltip = { PlainTooltip { Text(rightLabel) } },
            state = rememberTooltipState(),
        ) {
            FilledTonalIconButton(
                onClick = onRight,
                shapes = IconButtonDefaults.shapes(shape = trailingShape, pressedShape = pressedShape),
                colors = buttonColors,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(painterResource(R.drawable.ic_rotate_right), rightLabel)
            }
        }
    }
}

@Composable
private fun TextSizeBar(
    canvas: EditorCanvas,
    textSelectionRevision: Int,
    canUndo: Boolean,
    undo: () -> Unit,
) {
    var size by remember(canvas, textSelectionRevision) {
        mutableFloatStateOf(canvas.selectedTextSize())
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ActionIcon(R.drawable.ic_undo, R.string.undo, undo, canUndo)
        SizeSlider(R.string.text_size, size, 8f..96f, Modifier.weight(1f), canvas::commitStickerStyle) {
            size = it
            canvas.previewStickerSize(it)
        }
    }
}

@Composable
private fun PenOptionsBar(canvas: EditorCanvas, highlighter: Boolean) {
    val presets = if (highlighter) {
        listOf(
            Triple(R.string.stroke_thin, 30f, 8.dp),
            Triple(R.string.stroke_medium, 48f, 13.dp),
            Triple(R.string.stroke_thick, 72f, 18.dp),
        )
    } else {
        listOf(
            Triple(R.string.stroke_thin, 14f, 6.dp),
            Triple(R.string.stroke_medium, 24f, 11.dp),
            Triple(R.string.stroke_thick, 38f, 16.dp),
        )
    }
    var selectedWidth by remember(canvas, highlighter) {
        mutableFloatStateOf(if (highlighter) canvas.highlighterWidth else canvas.penWidth)
    }
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PenPalette(canvas, highlighter)
        VerticalDivider(
            modifier = Modifier.height(24.dp).padding(horizontal = 6.dp),
            color = colors.outlineVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(end = 4.dp),
        ) {
            for ((labelRes, width, dotSize) in presets) {
                val isSelected = kotlin.math.abs(selectedWidth - width) < 1f
                val label = stringResource(labelRes)
                FilledTonalIconButton(
                    onClick = {
                        selectedWidth = width
                        if (highlighter) canvas.highlighterWidth = width else canvas.penWidth = width
                    },
                    shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = if (isSelected) colors.primaryContainer else colors.surfaceContainerHighest,
                        contentColor = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                    ),
                    modifier = Modifier.size(40.dp).semantics {
                        contentDescription = label
                        selected = isSelected
                    },
                ) {
                    Box(
                        Modifier.size(dotSize).background(
                            if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            CircleShape,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun TextColorPalette(canvas: EditorCanvas, selectionRevision: Int) {
    val entries = listOf(
        R.string.black to AndroidColor.BLACK, R.string.white to AndroidColor.WHITE,
        R.string.red to AndroidColor.RED, R.string.yellow to AndroidColor.YELLOW,
        R.string.blue to AndroidColor.BLUE,
    )
    var selectedColor by remember(canvas, selectionRevision) { mutableIntStateOf(canvas.selectedTextColor()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        for ((label, color) in entries) {
            PenSwatch(label, Color(color), color == selectedColor) {
                selectedColor = color
                canvas.setStickerColor(color)
            }
        }
    }
}

@Composable
private fun StickerTextInput(value: String, change: (String) -> Unit, finish: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val done = {
        keyboard?.hide()
        finish()
    }
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    OutlinedTextField(
        value = value, onValueChange = { change(it.take(160)) },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp).focusRequester(focus),
        singleLine = true,
        label = { Text(stringResource(R.string.text_input)) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { done() }),
        trailingIcon = { ActionIcon(R.drawable.ic_check, R.string.apply_text, done) },
    )
}

@Composable
private fun PenPalette(canvas: EditorCanvas, highlighter: Boolean) {
    var ink by remember(canvas) { mutableIntStateOf(canvas.ink) }
    var highlight by remember(canvas) { mutableIntStateOf(canvas.highlightInk) }
    var mosaic by remember(canvas) { mutableStateOf(canvas.mosaicInk) }
    val pen = listOf(
        R.string.black to AndroidColor.BLACK, R.string.white to AndroidColor.WHITE,
        R.string.red to AndroidColor.RED, R.string.blue to AndroidColor.BLUE,
    )
    val highlights = listOf(
        R.string.yellow to AndroidColor.YELLOW, R.string.green to AndroidColor.GREEN,
        R.string.pink to AndroidColor.MAGENTA, R.string.cyan to AndroidColor.CYAN,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        for ((label, color) in if (highlighter) highlights else pen) {
            val selected = if (highlighter) color == highlight else !mosaic && color == ink
            PenSwatch(label, Color(color), selected) {
                if (highlighter) {
                    highlight = color
                    canvas.highlightInk = color
                } else {
                    ink = color
                    mosaic = false
                    canvas.ink = color
                    canvas.mosaicInk = false
                }
            }
        }
        if (!highlighter) PenSwatch(R.string.mosaic, null, mosaic) {
            mosaic = true
            canvas.mosaicInk = true
        }
    }
}

@Composable
private fun PenSwatch(@StringRes name: Int, color: Color?, checked: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val swatch = color ?: colors.surfaceContainerHigh
    val mark = if (color == null || color.alpha < 1f) colors.onSurface
        else if (swatch.luminance() > .32f) Color.Black else Color.White
    val label = stringResource(name)
    IconButton(
        onClick = choose,
        shapes = IconButtonDefaults.shapes(),
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = label
            selected = checked
        },
    ) {
        Box(
            Modifier.size(34.dp)
                .border(if (checked) 2.dp else 1.dp, if (checked) colors.primary else colors.outline, CircleShape)
                .padding(4.dp)
                .background(swatch, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (color == null) Icon(painterResource(R.drawable.ic_grid_on), null, Modifier.size(18.dp), mark)
            if (checked) Icon(
                painterResource(R.drawable.ic_check), null,
                if (color == null) Modifier.align(Alignment.BottomEnd).size(14.dp)
                    .background(colors.surfaceContainerHigh, CircleShape) else Modifier.size(18.dp),
                mark,
            )
        }
    }
}

@Composable
private fun SizeSlider(
    @StringRes label: Int,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    modifier: Modifier,
    finished: (() -> Unit)? = null,
    set: (Float) -> Unit,
) {
    val description = stringResource(label)
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(description, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.pixel_value, value.roundToInt()), style = MaterialTheme.typography.labelMedium)
        }
        Slider(
            value, set, Modifier.fillMaxWidth().semantics { contentDescription = description },
            valueRange = range,
            onValueChangeFinished = finished,
        )
    }
}

@Composable
private fun WorkspaceBack(back: () -> Unit) {
    // uwu SDK SettingsToolbarActionButton: 48 dp slot, 40 dp tonal circle, 16 dp arrow.
    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
        FilledTonalIconButton(
            onClick = back,
            shapes = IconButtonDefaults.shapes(),
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            modifier = Modifier.size(40.dp),
        ) {
            Icon(
                painterResource(R.drawable.ic_workspace_back),
                stringResource(R.string.exit_workspace),
                Modifier.size(16.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionIcon(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    click: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val description = stringResource(label)
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(description) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = click, enabled = enabled, shapes = IconButtonDefaults.shapes(), modifier = modifier) {
            Icon(painterResource(icon), description)
        }
    }
}
