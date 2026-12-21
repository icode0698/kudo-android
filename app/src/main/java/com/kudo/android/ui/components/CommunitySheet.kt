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
import androidx.compose.ui.draw.drawBehind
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
import kotlin.math.sqrt

private const val SheetExitStiffness = 1000f / 3f
private val SheetExitOmega = sqrt(SheetExitStiffness)
private const val SheetExitDistanceThreshold = 0.001f

internal val LocalSheetActions = staticCompositionLocalOf { false }
internal val LocalSheetBackdrop = staticCompositionLocalOf<Backdrop?> { null }
internal val LocalSheetInputBlocked = staticCompositionLocalOf { false }
internal val LocalSheetExpandGrowth = compositionLocalOf<Dp> { 0.dp }

/** Same-window sheet: children scroll first; downward overflow moves the panel. */
@Composable
internal fun CommunitySheet(
    visibility: MutableTransitionState<Boolean>, title: String, dismiss: () -> Unit,
    modifier: Modifier = Modifier, showTitle: Boolean = false, dismissEnabled: Boolean = true,
    scrollContent: Boolean = true, showActions: Boolean = false, maxHeightFraction: Float = 1f,
    expandable: Boolean = false, expandedTopInset: Dp = Dp.Unspecified,
    animateContentHeight: Boolean = false,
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
    var panelExpand by remember { mutableFloatStateOf(0f) }
    var expandJob by remember { mutableStateOf<Job?>(null) }
    var downDrag by remember { mutableFloatStateOf(0f) }
    var availableHeight by remember { mutableFloatStateOf(0f) }
    var restPanelPx by remember { mutableFloatStateOf(0f) }
    var pinned by remember { mutableStateOf(false) }
    var enterTravelPx by remember { mutableFloatStateOf(0f) }
    var releaseVelocity by remember { mutableFloatStateOf(0f) }
    val expandThreshold = with(density) { 20.dp.toPx() }
    val dismissThreshold = with(density) { 40.dp.toPx() }
    val expandedInsetPx by rememberUpdatedState(
        with(density) { if (expandedTopInset == Dp.Unspecified) 0f else expandedTopInset.toPx() }
    )
    fun expandLimitPx(): Float = (availableHeight - expandedInsetPx - restPanelPx).coerceAtLeast(0f)
    fun fullyExpanded(): Boolean = expandable && pinned && panelExpand >= expandLimitPx()
    fun partiallyExpanded(): Boolean = expandable && pinned && panelExpand > 0f && panelExpand < expandLimitPx()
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
    fun dragExpand(travel: Float): Float {
        if (!expandable || offset > 0f) return 0f
        if (!visibility.isIdle) return travel
        expandJob?.cancel()
        expandJob = null
        if (!pinned && restPanelPx > 0f) pinned = true
        if (!pinned) return travel
        val before = panelExpand
        panelExpand = (panelExpand + travel).coerceIn(0f, expandLimitPx())
        return panelExpand - before
    }
    fun releaseCollapsedGeometry() {
        if (pinned && panelExpand == 0f && offset == 0f) pinned = false
    }
    fun animatePanel(to: Float) {
        expandJob?.cancel()
        expandJob = scope.launch {
            val from = panelExpand
            Animatable(0f).animateTo(1f, spring(stiffness = Spring.StiffnessMediumLow)) {
                panelExpand = (from + (to - from) * value).coerceAtLeast(0f)
            }
            panelExpand = to
            releaseCollapsedGeometry()
            expandJob = null
        }
    }
    fun settleExpand(velocity: Float = 0f) {
        if (!visibility.isIdle) return
        if (fullyExpanded()) return
        val shouldExpand = velocity <= 0f && panelExpand >= expandThreshold
        animatePanel(if (shouldExpand) expandLimitPx() else 0f)
    }
    fun normalizedReleaseVelocity(velocityPx: Float): Float {
        if (velocityPx <= 0f) return 0f
        val lift = if (expandable && pinned) (expandLimitPx() - panelExpand).coerceAtLeast(0f) else 0f
        val travel = (panelHeight - offset - lift).coerceAtLeast(1f)
        return (velocityPx / travel).coerceAtMost(SheetExitOmega)
    }
    fun settleExpandedDismiss(velocityPx: Float = 0f) {
        if (downDrag == 0f) return
        val shouldDismiss = downDrag >= dismissThreshold
        downDrag = 0f
        if (shouldDismiss) {
            releaseVelocity = normalizedReleaseVelocity(velocityPx)
            currentDismiss()
        } else settling = scope.launch { Animatable(offset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { offset = value } }
    }
    fun settle(velocity: Float) {
        settling?.cancel()
        if (canDismiss && (offset > (panelHeight * 0.22f).coerceIn(minimum, maximum) ||
                (offset > minimum / 8 && velocity > flingSpeed))) {
            releaseVelocity = normalizedReleaseVelocity(velocity)
            currentDismiss()
        } else settling = scope.launch {
            Animatable(offset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { offset = value }
            releaseCollapsedGeometry()
        }
    }
    val nestedScroll = remember(density) { object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            if (fullyExpanded() && available.y < 0f) downDrag = 0f
            if (expandable && offset <= 0f && available.y < 0f && availableHeight > 0f && panelExpand < expandLimitPx()) {
                return Offset(0f, -dragExpand(-available.y))
            }
            if (offset > 0f && available.y < 0f) return Offset(0f, drag(available.y))
            return Offset.Zero
        }
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
            if (partiallyExpanded()) {
                val retracted = -dragExpand(-available.y)
                val rest = available.y - retracted
                if (rest <= 0f) return Offset(0f, retracted)
                val moved = drag(rest)
                return Offset(0f, retracted + moved)
            }
            val moved = drag(available.y)
            if (fullyExpanded()) downDrag += moved
            return Offset(0f, moved)
        }
        override suspend fun onPreFling(available: Velocity): Velocity {
            if (partiallyExpanded()) {
                settleExpand(available.y)
                return Velocity(0f, available.y)
            }
            if (fullyExpanded() && downDrag > 0f) { settleExpandedDismiss(available.y); return Velocity(0f, available.y) }
            if (offset <= 0f) {
                releaseCollapsedGeometry()
                return Velocity.Zero
            }
            settle(available.y)
            return Velocity(0f, available.y)
        }
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (expandable || offset <= 0f) return Velocity.Zero
            settle(available.y)
            return Velocity(0f, available.y)
        }
    } }
    BackHandler(visibility.targetState) {
        if (dismissEnabled) {
            releaseVelocity = 0f
            dismiss()
        }
    }
    LaunchedEffect(visibility.currentState, visibility.targetState) {
        if (!visibility.currentState && !visibility.targetState) {
            settling?.cancel(); expandJob?.cancel()
            offset = 0f; panelExpand = 0f
            downDrag = 0f; restPanelPx = 0f; pinned = false
            releaseVelocity = 0f
        }
    }
    AnimatedVisibility(visibility, modifier.fillMaxSize(), enter = EnterTransition.None, exit = ExitTransition.None) {
        val enterFraction = transition.animateFloat(
            transitionSpec = { tween(240) },
            label = "sheetEnterSlide"
        ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
        val exitProgress = remember { Animatable(0f) }
        transition.animateFloat(
            transitionSpec = {
                if (targetState == EnterExitState.Visible) tween(0)
                else spring(dampingRatio = 1f, stiffness = SheetExitStiffness, visibilityThreshold = SheetExitDistanceThreshold)
            },
            label = "sheetExitHold"
        ) { state -> if (state == EnterExitState.Visible) 0f else 1f }
        val enterAlpha = transition.animateFloat(
            transitionSpec = { tween(240) },
            label = "sheetScrimEnter"
        ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
        LaunchedEffect(visibility.targetState) {
            if (visibility.targetState) {
                releaseVelocity = 0f
                exitProgress.snapTo(0f)
                focus.requestFocus()
            } else {
                exitProgress.snapTo(0f)
                exitProgress.animateTo(
                    1f,
                    animationSpec = spring(
                        dampingRatio = 1f,
                        stiffness = SheetExitStiffness,
                        visibilityThreshold = SheetExitDistanceThreshold
                    ),
                    initialVelocity = releaseVelocity
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val maxHeightPx = with(density) { maxHeight.toPx() }
            val safe = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).asPaddingValues()
            LaunchedEffect(maxHeight) { availableHeight = maxHeightPx }
            val collapsedHeight = (maxHeight - safe.calculateTopPadding() - 12.dp).coerceAtLeast(48.dp) * maxHeightFraction
            val expandedHeight = if (expandable && expandedTopInset != Dp.Unspecified)
                (maxHeight - expandedTopInset).coerceAtLeast(48.dp) else collapsedHeight
            val growing = expandable && pinned
            val panelTarget = if (growing) expandedHeight else 0.dp
            val panelMin = if (growing) panelTarget else 0.dp
            val panelMax = if (growing) panelTarget else collapsedHeight
            Box(Modifier.fillMaxSize()
                .drawBehind {
                    val drag = (1f - offset / panelHeight).coerceIn(0f, 1f)
                    val enter = if (visibility.targetState) enterAlpha.value.coerceIn(0f, 1f) else 1f
                    val exit = if (!visibility.targetState) (1f - exitProgress.value).coerceIn(0f, 1f) else 1f
                    drawRect(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.38f * drag * enter * exit))
                }
                .then(if (dismissEnabled && visibility.targetState) Modifier.clickable(interactionSource = null,
                    indication = null, onClickLabel = "关闭弹窗") {
                    releaseVelocity = 0f
                    dismiss()
                } else Modifier)
                .testTag("modal-scrim"))
            Column(Modifier.align(Alignment.BottomCenter).padding(start = safe.calculateLeftPadding(LayoutDirection.Ltr), end = safe.calculateRightPadding(LayoutDirection.Ltr))
                .widthIn(max = 600.dp).fillMaxWidth()
                .heightIn(min = panelMin, max = panelMax)
                .then(if (animateContentHeight && !growing) Modifier.animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)) else Modifier)
                .offset {
                    val lift = if (expandable && pinned) (expandLimitPx() - panelExpand).coerceAtLeast(0f) else 0f
                    val travel = (panelHeight - offset - lift).coerceAtLeast(0f)
                    val exitLift = if (!visibility.targetState) exitProgress.value * travel else 0f
                    val enterTravel = if (expandable) maxHeightPx else enterTravelPx
                    val enterLift = if (visibility.targetState) (1f - enterFraction.value).coerceIn(0f, 1f) * enterTravel else 0f
                    IntOffset(0, (offset + lift + exitLift + enterLift).roundToInt())
                }
                .onSizeChanged { size ->
                    panelHeight = size.height.toFloat().coerceAtLeast(1f)
                    if (!expandable && enterTravelPx == 0f && size.height > 0) enterTravelPx = size.height.toFloat()
                    if (expandable && !pinned) restPanelPx = size.height.toFloat()
                }
                .then(if (backdrop != null) Modifier.drawBackdrop(backdrop, shape = { panelShape }, shadow = null, effects = {
                    if (canBlur) blur((if (light) 18.dp else 10.dp).toPx())
                    if (canRefract) lens(20.dp.toPx(), 40.dp.toPx(), depthEffect = true)
                }, onDrawSurface = {
                    drawRect(containerColor.copy(alpha = if (canBlur) surfaceAlpha ?: if (light) .68f else .52f else .94f))
                }) else Modifier.clip(panelShape).background(containerColor))
                .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = if (backdrop != null) .16f else .08f), panelShape)
                .nestedScroll(nestedScroll).focusRequester(focus)
                .focusProperties { onExit = { if (visibility.targetState && !inputBlocked) cancelFocusChange() } }.focusGroup()
                .pointerInput(Unit) { detectTapGestures(onTap = {}) }
                .semantics { dialog(); paneTitle = title }.testTag("liquid-action-sheet")) {
                Box(Modifier.fillMaxWidth().height(32.dp).testTag("sheet-drag-handle")
                    .draggable(rememberDraggableState { delta ->
                        if (expandable && offset <= 0f && partiallyExpanded()) {
                            if (delta < 0f) downDrag = 0f
                            val retracted = -dragExpand(-delta)
                            val rest = delta - retracted
                            if (rest > 0f) drag(rest)
                        } else {
                            if (fullyExpanded()) {
                                if (delta > 0f) downDrag += delta
                                else if (delta < 0f) downDrag = 0f
                            }
                            if (expandable && offset <= 0f && delta < 0f) dragExpand(-delta)
                            else drag(delta)
                        }
                    }, Orientation.Vertical, enabled = dismissEnabled,
                        onDragStarted = { settling?.cancel(); expandJob?.cancel(); expandJob = null },
                        onDragStopped = { velocity ->
                            if (fullyExpanded()) {
                                if (downDrag > 0f) settleExpandedDismiss(velocity) else settle(velocity)
                            } else if (expandable && offset <= 0f && panelExpand > 0f) settleExpand()
                            else settle(velocity)
                        }), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(36.dp).height(5.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f), RoundedCornerShape(3.dp)))
                }
                if (showTitle) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 14.dp)) {
                    Text(title, Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
                }
                CompositionLocalProvider(
                    LocalSheetExpandGrowth provides with(density) { (if (pinned) expandLimitPx() else 0f).toDp() }
                ) {
                    Column(Modifier.weight(1f, fill = expandable && pinned)
                        .then(if (scrollContent) Modifier.verticalScroll(rememberScrollState()) else Modifier)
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
