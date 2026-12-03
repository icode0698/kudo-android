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
import androidx.compose.ui.graphics.graphicsLayer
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
/** 展开行程定型后内容区可用的额外高度。整段手势恒定，LazyColumn 只重测一次。 */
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
    var expanded by remember { mutableStateOf(false) }
    var expandDrag by remember { mutableFloatStateOf(0f) }
    // 展开行程：0 = 完全折叠的视觉位置，expandLimitPx = 完全展开。只驱动合成层位移，不改布局高度。
    var panelExpand by remember { mutableFloatStateOf(0f) }
    var expandJob by remember { mutableStateOf<Job?>(null) }
    var downDrag by remember { mutableFloatStateOf(0f) }
    var availableHeight by remember { mutableFloatStateOf(0f) }
    // 静止态面板实测高度。进入动画与内容加载期间会变化，首次上滑时定型；之后面板高度恒为终值。
    var restPanelPx by remember { mutableFloatStateOf(0f) }
    var pinned by remember { mutableStateOf(false) }
    val gestureThreshold = with(density) { 40.dp.toPx() }
    // 到顶前 16dp 就交还滚动权：面板只用合成层补完剩余距离，列表当帧即可滚动。
    val earlyCommitPx = with(density) { 16.dp.toPx() }
    val expandedInsetPx = with(density) { if (expandedTopInset == Dp.Unspecified) 0f else expandedTopInset.toPx() }
    fun expandLimitPx(): Float = (availableHeight - expandedInsetPx - restPanelPx).coerceAtLeast(0f)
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
    /** 返回本次真正用于展开的上滑量；未消费的部分由 onPreScroll 当帧透传给内容区。 */
    fun dragExpand(delta: Float): Float {
        if (!expandable || expanded || offset > 0f) return 0f
        expandDrag += delta
        // 进入动画未结束时不改任何几何量：slideIn 按面板尺寸取样，期间改高度会让窗口重播弹出。
        // 手势量累积但不透传，冻结内容区；动画结束由 LaunchedEffect 把累积量作废。
        if (!visibility.isIdle) return delta
        expandJob?.cancel()
        expandJob = null
        // 首次上滑定型面板高度与内容高度：之后整段手势只改合成层位移，布局/采样源全程不变。
        if (!pinned && restPanelPx > 0f) pinned = true
        val limit = expandLimitPx()
        val before = panelExpand
        panelExpand = (panelExpand + delta).coerceIn(0f, limit)
        if (limit > 0f && panelExpand >= limit - earlyCommitPx) {
            // 到顶前就把滚动权交还内容区，剩余距离由 spring 补完，消除切换延迟。
            expanded = true
            expandDrag = 0f
            val from = panelExpand
            expandJob = scope.launch {
                Animatable(0f).animateTo(1f, spring(stiffness = Spring.StiffnessMediumLow)) {
                    panelExpand = (from + (limit - from) * value).coerceAtMost(limit)
                }
                expandJob = null
            }
        }
        return panelExpand - before
    }
    /** 回弹：只动合成层位移，spring 全程不触发 measure/layout。 */
    fun animatePanel(to: Float, onEnd: () -> Unit = {}) {
        expandJob?.cancel()
        expandJob = scope.launch {
            val from = panelExpand
            Animatable(0f).animateTo(1f, spring(stiffness = Spring.StiffnessMediumLow)) {
                panelExpand = (from + (to - from) * value).coerceAtLeast(0f)
            }
            onEnd()
            expandJob = null
        }
    }
    fun settleExpand() {
        // fling / 把手抬手也会进来，这里补上进入动画保护，避免动画期间提交展开导致窗口重播。
        if (!visibility.isIdle) { expandDrag = 0f; return }
        if (expandDrag == 0f) return
        val shouldExpand = expandDrag >= gestureThreshold
        expandDrag = 0f
        if (!shouldExpand) { animatePanel(0f); return }
        expanded = true
        animatePanel(expandLimitPx())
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
            // 方向反转时清掉上一次下滑的累计量，避免抬手后误判为下滑关闭
            if (expanded && available.y < 0f) downDrag = 0f
            // 到顶后不再全量消费上滑，直接透传给内容区，避免展开动画期间手指不离屏却滚不动列表。
            if (expandable && !expanded && offset <= 0f && available.y < 0f && availableHeight > 0f && panelExpand < expandLimitPx()) {
                return Offset(0f, -dragExpand(-available.y))
            }
            if (offset > 0f && available.y < 0f) return Offset(0f, drag(available.y))
            return Offset.Zero
        }
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
            val consumed = drag(available.y)
            if (expanded) downDrag += consumed
            return Offset(0f, consumed)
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
            offset = 0f; expanded = false; expandDrag = 0f; panelExpand = 0f
            downDrag = 0f; restPanelPx = 0f; pinned = false
        } else if (visibility.isIdle) {
            // 进入动画期间累积的上滑量在动画结束后作废：那段手势没有改变面板高度，
            // 若保留会在松手时突然展开，用户感受是"没滑却自己展开"。
            expandDrag = 0f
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
            // 面板高度只有两个值：折叠态按内容自适应，首次上滑定型后恒为 expandedHeight。
            // 跟手的 0→limit 全由合成层 translationY 表达，绝不逐帧改 heightIn：
            // 布局与 backdrop 采样源整段手势不变，这是消除逐帧卡顿的关键。
            val growing = expandable && (pinned || expanded)
            val panelTarget = if (growing) expandedHeight else 0.dp
            val panelMin = if (growing) panelTarget else 0.dp
            val panelMax = if (growing) panelTarget else collapsedHeight
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.38f * (1f - offset / panelHeight).coerceIn(0f, 1f)))
                .clickable(interactionSource = null, indication = null, onClickLabel = "关闭弹窗") { if (dismissEnabled) dismiss() }
                .testTag("modal-scrim"))
            Column(Modifier.align(Alignment.BottomCenter).padding(start = safe.calculateLeftPadding(LayoutDirection.Ltr), end = safe.calculateRightPadding(LayoutDirection.Ltr))
                .widthIn(max = 600.dp).fillMaxWidth()
                .heightIn(min = panelMin, max = panelMax)
                .then(if (animateContentHeight && !growing) Modifier.animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)) else Modifier)
                // 可展开面板的进入位移取固定的屏幕高度，不再取面板当前高度：
                // 否则弹出动画期间展开导致面板高度变化，slideIn 会重新取样而重播。
                .animateEnterExit(
                    enter = slideInVertically(tween(240)) { if (expandable) with(density) { maxHeight.toPx().roundToInt() } else it },
                    exit = slideOutVertically(tween(180)) { if (expandable) with(density) { maxHeight.toPx().roundToInt() } else it })
                .offset { IntOffset(0, offset.roundToInt()) }
                // 展开行程只改合成层位移：面板高度、采样源、内容布局在整段手势中都不变。
                .graphicsLayer { translationY = if (expandable && pinned) (expandLimitPx() - panelExpand).coerceAtLeast(0f) else 0f }
                .onSizeChanged { size ->
                    panelHeight = size.height.toFloat().coerceAtLeast(1f)
                    // 折叠态实测高度用于计算展开行程；一旦定型就不再跟随尺寸变化。
                    if (expandable && !pinned) restPanelPx = size.height.toFloat()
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
                        else {
                            // 与内容区 onPreScroll 对称：展开态一旦上滑，作废之前攒的下滑累计量
                            if (expanded) {
                                if (delta > 0f) downDrag += delta
                                else if (delta < 0f) downDrag = 0f
                            }
                            drag(delta)
                        }
                    }, Orientation.Vertical, enabled = dismissEnabled,
                        onDragStarted = { settling?.cancel(); expandJob?.cancel(); expandJob = null },
                        onDragStopped = { velocity ->
                            if (expandDrag > 0f) settleExpand()
                            else if (expanded && downDrag > 0f) settleExpandedDismiss()
                            else if (!expanded && panelExpand > 0f) animatePanel(0f)
                            else settle(velocity)
                        }), contentAlignment = Alignment.Center) {
                    Box(Modifier.width(36.dp).height(5.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.24f), RoundedCornerShape(3.dp)))
                }
                if (showTitle) Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 14.dp)) {
                    Text(title, Modifier.align(Alignment.Center), style = MaterialTheme.typography.titleMedium)
                }
                // 展开行程定型后内容高度一次给到终值，整段手势不再变化；LazyColumn 的
                // heightIn(max=480+growth) 只在首次上滑时重测一次，之后不重建滚动容器。
                // 展开态让内容 Column 填满面板剩余空间：回复少时内容下方原本留白属于面板、
                // 不在 verticalScroll 内，滑动那段无法派发 nested scroll，窗口下滑关闭无响应。
                // fill 只随 pinned 一次性切换（与面板高度定型同帧、animateContentSize 已移除），
                // 子项仍从顶部排布，LazyColumn 高度由内容决定，不会把底部提示推到底部。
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
