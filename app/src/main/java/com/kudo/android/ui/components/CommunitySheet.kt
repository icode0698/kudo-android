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
internal val LocalSheetExpanded = staticCompositionLocalOf { false }
/** 折叠态上滑跟手展开时面板的增长量。内容区可用它只改变高度数值，不在手势中重建滚动容器。
 * 拖动期间每帧变化，用 compositionLocalOf 只通知真正读取它的内容区，避免广播整棵子树。 */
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
    var expandStart by remember { mutableFloatStateOf(0f) }
    var expandDrag by remember { mutableFloatStateOf(0f) }
    var panelExpand by remember { mutableFloatStateOf(0f) }
    var expandJob by remember { mutableStateOf<Job?>(null) }
    var downDrag by remember { mutableFloatStateOf(0f) }
    var availableHeight by remember { mutableFloatStateOf(0f) }
    // 展开补间的高度补偿：面板高度先一次性到终值，用合成层位移补回视觉位置。
    // spring 只动 translationY，不逐帧改 heightIn，避免 LazyColumn 重测与 backdrop 按新尺寸重采样。
    var expandLayerOffset by remember { mutableFloatStateOf(0f) }
    val gestureThreshold = with(density) { 40.dp.toPx() }
    val expandedInsetPx = with(density) { if (expandedTopInset == Dp.Unspecified) 0f else expandedTopInset.toPx() }
    fun expandLimit(): Float = (availableHeight - expandedInsetPx - expandStart).coerceAtLeast(0f)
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
        val firstMove = expandDrag == 0f
        expandDrag += delta
        // 进入动画尚未结束时不改面板高度：slideIn 的位移量按面板尺寸取样，动画期间改高度
        // 会让进入动画重新取样，表现为窗口重新从底部弹出。手势量先累积，动画结束后再响应。
        if (!visibility.isIdle) return
        // 只有从完全折叠态起手才记录起点；动画中途再次上滑时 expandDrag 已被清零，
        // 若此时重取 panelHeight 会把动画中间高度当成起点，造成面板突然变高
        if (firstMove && panelExpand == 0f && expandJob == null) expandStart = panelHeight
        expandJob?.cancel()
        expandJob = null
        panelExpand = (panelExpand + delta).coerceIn(0f, expandLimit())
    }
    fun animatePanel(to: Float, onEnd: () -> Unit = {}) {
        expandJob?.cancel()
        expandJob = scope.launch {
            Animatable(panelExpand).animateTo(to, spring(stiffness = Spring.StiffnessMediumLow)) { panelExpand = value }
            onEnd()
            expandJob = null
        }
    }
    fun settleExpand() {
        if (expandDrag == 0f) return
        val shouldExpand = expandDrag >= gestureThreshold
        expandDrag = 0f
        if (!shouldExpand) { animatePanel(0f); return }
        // 高度一次性到终值，视觉位置由合成层位移补回：spring 只动 translationY，
        // 不逐帧改 heightIn，避免 LazyColumn 重测与 backdrop 按新尺寸重采样造成的卡顿。
        val previous = panelExpand
        val limit = expandLimit()
        panelExpand = limit
        // 展开标记提前到判定成功时：内容结构与上滑透传立即生效，不必等动画结束。
        expanded = true
        expandLayerOffset = (limit - previous).coerceAtLeast(0f)
        expandJob?.cancel()
        expandJob = scope.launch {
            Animatable(expandLayerOffset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { expandLayerOffset = value }
            expandJob = null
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
            // 方向反转时清掉上一次下滑的累计量，避免抬手后误判为下滑关闭
            if (expanded && available.y < 0f) downDrag = 0f
            // 到顶后不再全量消费上滑，直接透传给内容区，避免展开动画期间手指不离屏却滚不动列表。
            if (expandable && !expanded && offset <= 0f && available.y < 0f && availableHeight > 0f && panelExpand < expandLimit()) {
                dragExpand(-available.y)
                return Offset(0f, available.y)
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
            offset = 0f; expanded = false; expandStart = 0f; expandDrag = 0f; panelExpand = 0f
            downDrag = 0f; expandLayerOffset = 0f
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
            // 展开全程只用一个高度来源：拖动 / 动画写入 panelExpand，面板高度 = 起点 + 增量。
            // 不再用 expanded 状态在动画中途切换到 expandedHeight，也不让内容 fill 把面板撑到 maxPanelHeight。
            // grow 只由面板实际高度驱动：进入动画期间累积的 expandDrag 尚未改变高度，
            // 不能让 growing 提前为真，否则 panelTarget 会用尚未初始化的 expandStart 把面板压成 0 高。
            val growing = expandable && (expanded || panelExpand > 0f)
            val panelTarget = if (growing) {
                val start = with(density) { expandStart.toDp() }
                val grown = with(density) { panelExpand.toDp() }
                (start + grown).coerceAtLeast(0.dp).coerceAtMost(expandedHeight)
            } else 0.dp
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
                // 展开补间只动合成层位移：高度已一次性到终值，这里把视觉位置补回起点后平滑归零。
                .graphicsLayer { translationY = expandLayerOffset }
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
                        else {
                            // 与内容区 onPreScroll 对称：展开态一旦上滑，作废之前攒的下滑累计量
                            if (expanded) {
                                if (delta > 0f) downDrag += delta
                                else if (delta < 0f) downDrag = 0f
                            }
                            drag(delta)
                        }
                    }, Orientation.Vertical, enabled = dismissEnabled,
                        onDragStarted = {
                            settling?.cancel(); expandJob?.cancel(); expandJob = null
                            // 展开补间被打断时合成层位移平滑归零，避免停在"高度已到终值但视觉仍被下推"的中间态
                            if (expandLayerOffset > 0f) expandJob = scope.launch {
                                Animatable(expandLayerOffset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { expandLayerOffset = value }
                                expandJob = null
                            }
                        },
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
                // 只在展开动画真正完成后才切换内容区结构。若拖动第一帧就移除 verticalScroll、
                // 把 weight 切成 fill 并让 LazyColumn 改 fillMaxHeight，会在手势进行中重建滚动
                // 容器、打断嵌套滚动，导致内容区上滑只跟手一帧就回弹。拖动中的高度跟随改由
                // LocalSheetExpandGrowth 传数值，保持 modifier 类型不变。
                val sheetFilling = expanded
                CompositionLocalProvider(
                    LocalSheetExpanded provides sheetFilling,
                    LocalSheetExpandGrowth provides with(density) { panelExpand.toDp() }
                ) {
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
