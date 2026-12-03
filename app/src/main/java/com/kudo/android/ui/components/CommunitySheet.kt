package com.kudo.android.ui.components

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.kudo.android.data.GlassMode
import com.kudo.android.ui.theme.LocalDisplaySettings
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val LocalSheetActions = staticCompositionLocalOf { false }
internal val LocalSheetBackdrop = staticCompositionLocalOf<Backdrop?> { null }
internal val LocalSheetInputBlocked = staticCompositionLocalOf { false }
internal val LocalSheetExpanded = staticCompositionLocalOf { false }

/** Same-window sheet: children scroll first; downward overflow moves the panel. */
@Composable
internal fun CommunitySheet(
    visibility: MutableTransitionState<Boolean>, title: String, dismiss: () -> Unit,
    modifier: Modifier = Modifier, showTitle: Boolean = false, dismissEnabled: Boolean = true,
    scrollContent: Boolean = true, showActions: Boolean = false, maxHeightFraction: Float = 1f,
    expandable: Boolean = false, expandedTopInset: Dp = Dp.Unspecified,
    containerColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.surface,
    backdrop: Backdrop? = LocalSheetBackdrop.current,
    glass: GlassMode = LocalDisplaySettings.current.glass,
    surfaceAlpha: Float? = null,
    contentPadding: PaddingValues = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
    actions: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    require(maxHeightFraction > 0f && maxHeightFraction <= 1f)
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    var offset by remember { mutableFloatStateOf(0f) }
    var panelHeight by remember { mutableFloatStateOf(1f) }
    var settling by remember { mutableStateOf<Job?>(null) }
    var expanded by remember { mutableStateOf(false) }
    var expandStart by remember { mutableFloatStateOf(0f) }
    var expandDrag by remember { mutableFloatStateOf(0f) }
    var panelExpand by remember { mutableFloatStateOf(0f) }
    var expandJob by remember { mutableStateOf<Job?>(null) }
    var downDrag by remember { mutableFloatStateOf(0f) }
    var availableHeight by remember { mutableFloatStateOf(0f) }
    val gestureThreshold = with(density) { 40.dp.toPx() }
    val expandedInsetPx = with(density) { if (expandedTopInset == Dp.Unspecified) 0f else expandedTopInset.toPx() }
    val currentDismiss by rememberUpdatedState(dismiss)
    val canDismiss by rememberUpdatedState(dismissEnabled && visibility.targetState)
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val inputBlocked = LocalSheetInputBlocked.current
    val canBlur = backdrop != null && glass != GlassMode.TRANSLUCENT && Build.VERSION.SDK_INT >= 31
    val canRefract = backdrop != null && glass == GlassMode.LIQUID && Build.VERSION.SDK_INT >= 33
    val panelShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val minimum = with(density) { 72.dp.toPx() }
    val maximum = with(density) { 160.dp.toPx() }
    val flingSpeed = with(density) { 1000.dp.toPx() }
    fun drag(delta: Float): Float {
        if (!canDismiss) return 0f
        settling?.cancel()
        val old = offset
        offset = (offset + delta).coerceIn(0f, panelHeight)
        return offset - old
    }
    fun dragExpand(delta: Float) {
        if (!expandable || expanded || offset > 0f) return
        if (expandDrag == 0f) expandStart = panelHeight
        expandJob?.cancel()
        expandJob = null
        expandDrag += delta
        val limit = (availableHeight - expandedInsetPx - expandStart).coerceAtLeast(0f)
        panelExpand = (panelExpand + delta).coerceIn(0f, limit)
    }
    fun settleExpand() {
        if (expandDrag == 0f) return
        expandJob?.cancel()
        val shouldExpand = expandDrag >= gestureThreshold
        expandDrag = 0f
        if (shouldExpand) {
            expanded = true
            val limit = (availableHeight - expandedInsetPx - expandStart).coerceAtLeast(0f)
            expandJob = scope.launch {
                Animatable(panelExpand).animateTo(limit, spring(stiffness = Spring.StiffnessMediumLow)) { panelExpand = value }
                expandJob = null
            }
        } else {
            expandJob = scope.launch {
                Animatable(panelExpand).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { panelExpand = value }
                expandJob = null
            }
        }
    }
    fun settleExpandedDismiss() {
        if (downDrag == 0f) return
        val shouldDismiss = downDrag >= gestureThreshold
        downDrag = 0f
        if (shouldDismiss) currentDismiss()
        else settling = scope.launch { Animatable(offset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { offset = value } }
    }
    fun settle(velocity: Float) {
        settling?.cancel()
        if (canDismiss && (offset > (panelHeight * 0.22f).coerceIn(minimum, maximum) ||
                (offset > minimum / 8 && velocity > flingSpeed))) currentDismiss()
        else settling = scope.launch { Animatable(offset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { offset = value } }
    }
    val nestedScroll = remember(density) { object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            if (expandable && !expanded && offset <= 0f && available.y < 0f) {
                dragExpand(-available.y)
                return Offset(0f, available.y)
            }
            if (offset > 0f && available.y < 0f) return Offset(0f, drag(available.y))
            return Offset.Zero
        }
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
            if (expanded) downDrag += available.y
            return Offset(0f, drag(available.y))
        }
        override suspend fun onPreFling(available: Velocity): Velocity {
            if (expandDrag > 0f) { settleExpand(); return Velocity(0f, available.y) }
            if (expanded && downDrag > 0f) { settleExpandedDismiss(); return Velocity(0f, available.y) }
            if (offset <= 0f) return Velocity.Zero
            settle(available.y)
            return Velocity(0f, available.y)
        }
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (expandDrag > 0f) { settleExpand(); return Velocity(0f, available.y) }
            if (expanded && downDrag > 0f) { settleExpandedDismiss(); return Velocity(0f, available.y) }
            if (offset <= 0f) return Velocity.Zero
            settle(available.y)
            return Velocity(0f, available.y)
        }
    } }
    BackHandler(visibility.targetState) { if (dismissEnabled) dismiss() }
    LaunchedEffect(visibility.currentState, visibility.targetState) {
        if (!visibility.currentState && !visibility.targetState) {
            settling?.cancel(); expandJob?.cancel()
            offset = 0f; expanded = false; expandStart = 0f; expandDrag = 0f; panelExpand = 0f; downDrag = 0f
        }
    }
    AnimatedVisibility(visibility, modifier.fillMaxSize(), enter = fadeIn(tween(180)), exit = fadeOut(tween(160))) {
        LaunchedEffect(visibility.targetState) { if (visibility.targetState) focus.requestFocus() }
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val safe = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).asPaddingValues()
            LaunchedEffect(maxHeight) { availableHeight = with(density) { maxHeight.toPx() } }
            val collapsedHeight = (maxHeight - safe.calculateTopPadding() - 12.dp).coerceAtLeast(48.dp) * maxHeightFraction
            val expandedHeight = if (expandable && expandedTopInset != Dp.Unspecified)
                (maxHeight - expandedTopInset).coerceAtLeast(48.dp) else collapsedHeight
            val panelTarget = if (expandable && expanded && expandJob == null) expandedHeight
            else if (expandable) {
                val start = with(density) { expandStart.toDp() }
                val grown = with(density) { panelExpand.toDp() }
                (start + grown).coerceAtLeast(0.dp).coerceAtMost(expandedHeight)
            } else 0.dp
            val maxPanelHeight = collapsedHeight.coerceAtLeast(panelTarget)
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.38f * (1f - offset / panelHeight).coerceIn(0f, 1f)))
                .clickable(interactionSource = null, indication = null, onClickLabel = "关闭弹窗") { if (dismissEnabled) dismiss() }
                .testTag("modal-scrim"))
            Column(Modifier.align(Alignment.BottomCenter).padding(start = safe.calculateLeftPadding(LayoutDirection.Ltr), end = safe.calculateRightPadding(LayoutDirection.Ltr))
                .widthIn(max = 600.dp).fillMaxWidth()
                .heightIn(min = panelTarget, max = maxPanelHeight)
                .animateEnterExit(enter = slideInVertically(tween(240)) { it }, exit = slideOutVertically(tween(180)) { it })
                .offset { IntOffset(0, offset.roundToInt()) }
                .onSizeChanged { size ->
                    panelHeight = size.height.toFloat().coerceAtLeast(1f)
                    if (expandable && !expanded && expandDrag == 0f && panelExpand == 0f && expandJob == null)
                        expandStart = size.height.toFloat()
                }
                .clip(panelShape)
                .then(if (backdrop != null) Modifier.drawBackdrop(backdrop, shape = { panelShape }, effects = {
                    if (canBlur) blur((if (light) 18.dp else 10.dp).toPx())
                    if (canRefract) lens(20.dp.toPx(), 40.dp.toPx(), depthEffect = true)
                }, onDrawSurface = {
                    drawRect(containerColor.copy(alpha = if (canBlur) surfaceAlpha ?: if (light) .68f else .52f else .94f))
                }) else Modifier.background(containerColor))
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = if (backdrop != null) .16f else .08f), panelShape)
                .nestedScroll(nestedScroll).focusRequester(focus)
                .focusProperties { onExit = { if (visibility.targetState && !inputBlocked) cancelFocusChange() } }.focusGroup()
                .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                .semantics { dialog(); paneTitle = title }.testTag("liquid-action-sheet")) {
                Box(Modifier.fillMaxWidth().height(32.dp).testTag("sheet-drag-handle")
                    .draggable(rememberDraggableState { delta ->
                        if (expandable && !expanded && offset <= 0f && delta < 0f) dragExpand(-delta)
                        else { if (expanded && delta > 0f) downDrag += delta; drag(delta) }
                    }, Orientation.Vertical, enabled = dismissEnabled,
                        onDragStarted = { settling?.cancel(); expandJob?.cancel(); expandJob = null },
                        onDragStopped = { velocity ->
                            if (expandDrag > 0f) settleExpand()
                            else if (expanded && downDrag > 0f) settleExpandedDismiss()
                            else settle(velocity)
                        }), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(36.dp).height(5.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f), RoundedCornerShape(3.dp)))
                }
                if (showTitle) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 14.dp)) {
                    Text(title, Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
                }
                val sheetFilling = expandable && (expanded || panelExpand > 0f)
                CompositionLocalProvider(LocalSheetExpanded provides sheetFilling) {
                    Column(Modifier.weight(1f, fill = sheetFilling)
                        .then(if (scrollContent && !sheetFilling) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                        .padding(contentPadding), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
                }
                if (showActions) CompositionLocalProvider(LocalSheetActions provides true) {
                    Row(Modifier.fillMaxWidth().background(androidx.compose.ui.graphics.Color.Transparent).navigationBarsPadding(),
                        verticalAlignment = Alignment.CenterVertically, content = actions)
                } else Spacer(Modifier.navigationBarsPadding())
            }
        }
    }
}
