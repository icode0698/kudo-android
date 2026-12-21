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
    // 展开行程：0 = 完全折叠的视觉位置，expandLimitPx = 完全展开。只驱动合成层位移，不改布局高度。
    var panelExpand by remember { mutableFloatStateOf(0f) }
    var expandJob by remember { mutableStateOf<Job?>(null) }
    var downDrag by remember { mutableFloatStateOf(0f) }
    var availableHeight by remember { mutableFloatStateOf(0f) }
    // 静止态面板实测高度。入场动画与内容加载期间会变化，首次手势当帧定型；之后面板高度恒为终值。
    var restPanelPx by remember { mutableFloatStateOf(0f) }
    var pinned by remember { mutableStateOf(false) }
    // 非展开面板进入位移的取样距离：进场首帧按实测高度冻结，内容晚到长高也不改变行程。
    // 注意系统返回键/遮罩关闭后的重新打开会重建 AnimatedVisibility 内容，这里随之归零重新取样。
    var enterTravelPx by remember { mutableFloatStateOf(0f) }
    // 展开与到顶后下滑关闭使用独立阈值：展开 20dp 便于起手，关闭保持 40dp 避免到顶后轻微回拖误触。
    val expandThreshold = with(density) { 20.dp.toPx() }
    val dismissThreshold = with(density) { 40.dp.toPx() }
    // 顶栏 inset 由 TopicScreen 在顶栏测量后异步写入，展开行程上限必须读到最新值：
    // 这里原来是普通 Float，被 remember(density) 的嵌套滚动连接在创建时捕获成初值 0，
    // 于是布局已按新 inset 停到顶栏下方，onPreScroll 仍按旧上限继续吃上滑，
    // 表现为面板看起来到顶、列表还要多滑约一个顶栏高度才开始滚。
    // 换成 rememberUpdatedState 后，布局、把手、嵌套滚动都经 expandLimitPx() 读同一份最新值，
    // 连接本身仍然只创建一次。
    val expandedInsetPx by rememberUpdatedState(
        with(density) { if (expandedTopInset == Dp.Unspecified) 0f else expandedTopInset.toPx() }
    )
    fun expandLimitPx(): Float = (availableHeight - expandedInsetPx - restPanelPx).coerceAtLeast(0f)
    // 展开完成与到顶都由行程派生，交接帧不再写 expanded 标志。
    // 前者用于下滑关闭判定（即使面板已被拖离顶部仍保持展开态语义），后者用于列表滚动交接。
    fun fullyExpanded(): Boolean = expandable && pinned && panelExpand >= expandLimitPx()
    // 行程已撑开但没有到顶：此时下拉先退回行程，退到折叠位置后才转成下拉关闭。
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
    /** 展开行程的唯一写入口：正数撑开、负数退回，返回本次真正写入的行程量。
     *  进入动画期间与几何未定型时返回传入量，按「已消费但不写入」冻结内容区与把手。 */
    fun dragExpand(travel: Float): Float {
        if (!expandable || offset > 0f) return 0f
        // 进入动画未结束时不改任何几何量：slideIn 按面板尺寸取样，期间改高度会让窗口重播弹出。
        // 只冻结内容区，手势量不入账也不透传，动画结束后没有需要作废的累积量。
        if (!visibility.isIdle) return travel
        expandJob?.cancel()
        expandJob = null
        // 几何定型放在首次手势当帧，而不是进入动画结束后的静止帧：
        // 回复可能晚于入场动画才加载完，提前定型会把占位内容的高度锁死，
        // 同时移除 animateContentSize，面板就停在过矮的高度。
        // 这个时点仍在进入动画之后，slideIn 按 maxHeight 取样，不会重播。
        if (!pinned && restPanelPx > 0f) pinned = true
        // 极早期尚未定型（内容还没测量出高度）时冻结内容区，不写入任何几何量。
        if (!pinned) return travel
        val before = panelExpand
        panelExpand = (panelExpand + travel).coerceIn(0f, expandLimitPx())
        // 到顶只靠 coerceIn 截断：交接帧不再写 expanded/expandDrag、不再起 spring。
        // 这样首次到顶与「下滑归位后继续上滑」都是单浮点钳位，余量由同一嵌套滚动派发交给内容区。
        return panelExpand - before
    }
    fun releaseCollapsedGeometry() {
        if (pinned && panelExpand == 0f && offset == 0f) pinned = false
    }
    /** 回弹期间只移动面板，回到折叠位置后恢复按内容测量。 */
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
        // fling / 把手抬手也会进来，这里补上进入动画保护，避免动画期间提交展开导致窗口重播。
        if (!visibility.isIdle) return
        // 连续上滑已经到顶时，fling 由内容区处理。
        if (fullyExpanded()) return
        val shouldExpand = velocity <= 0f && panelExpand >= expandThreshold
        animatePanel(if (shouldExpand) expandLimitPx() else 0f)
    }
    fun settleExpandedDismiss() {
        if (downDrag == 0f) return
        val shouldDismiss = downDrag >= dismissThreshold
        downDrag = 0f
        if (shouldDismiss) currentDismiss()
        else settling = scope.launch { Animatable(offset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { offset = value } }
    }
    fun settle(velocity: Float) {
        settling?.cancel()
        if (canDismiss && (offset > (panelHeight * 0.22f).coerceIn(minimum, maximum) ||
                (offset > minimum / 8 && velocity > flingSpeed))) currentDismiss()
        else settling = scope.launch {
            Animatable(offset).animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow)) { offset = value }
            releaseCollapsedGeometry()
        }
    }
    val nestedScroll = remember(density) { object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            // 方向反转时清掉上一次下滑的累计量，避免抬手后误判为下滑关闭
            if (fullyExpanded() && available.y < 0f) downDrag = 0f
            // 展开行程只消费到顶所需的上滑量，多余部分当帧透传给内容区。
            // 到顶后该条件自然失效，下一帧直接返回 Offset.Zero——与 offset 归零后的路径完全同构。
            if (expandable && offset <= 0f && available.y < 0f && availableHeight > 0f && panelExpand < expandLimitPx()) {
                return Offset(0f, -dragExpand(-available.y))
            }
            if (offset > 0f && available.y < 0f) return Offset(0f, drag(available.y))
            return Offset.Zero
        }
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
            // 展开途中下拉：先退回展开行程，退到折叠位置后才累计下拉关闭——与把手共用同一条规则。
            // 此前这一支直接 drag()，offset>0 会让抬手的展开回弹条件失效，面板停在半开位置。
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
            if (fullyExpanded() && downDrag > 0f) { settleExpandedDismiss(); return Velocity(0f, available.y) }
            if (offset <= 0f) {
                releaseCollapsedGeometry()
                return Velocity.Zero
            }
            settle(available.y)
            return Velocity(0f, available.y)
        }
        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            // 可展开面板已在 onPreFling 结算本次松手，剩余速度可能已被消费为零。
            if (expandable || offset <= 0f) return Velocity.Zero
            settle(available.y)
            return Velocity(0f, available.y)
        }
    } }
    BackHandler(visibility.targetState) { if (dismissEnabled) dismiss() }
    LaunchedEffect(visibility.currentState, visibility.targetState) {
        if (!visibility.currentState && !visibility.targetState) {
            settling?.cancel(); expandJob?.cancel()
            offset = 0f; panelExpand = 0f
            downDrag = 0f; restPanelPx = 0f; pinned = false
        }
    }
    // 几何定型（pinned）改由首次手势当帧触发，见 dragExpand。
    // 用户还没起手时面板保持折叠态按内容自适应、animateContentSize 保持启用，
    // 晚到的回复不会因为「入场动画结束即定型」而停在占位高度上。
    // 定型后折叠视觉不变：面板高度变 expandedHeight 的同时 .offset 补上 expandLimit，
    // 顶部仍停在 maxHeight - restPanelPx，用户看到的折叠位置逐像素一致；且此后整段手势不再改布局。
    // 进场与退场都不再用根节点的 fadeIn/fadeOut：那会给整屏（连同玻璃 RenderEffect 子树）套 alpha 层，
    // 退出时每帧整屏离屏合成。面板改为只位移不淡出；遮罩透明度改在 drawBehind 里按进度画，不触发重组。
    // AnimatedVisibility 作用域里的 transition 是 Transition<EnterExitState>，不是 Boolean。
    AnimatedVisibility(visibility, modifier.fillMaxSize(), enter = EnterTransition.None, exit = ExitTransition.None) {
        // 进入位移与退出位移都注册在同一个 Transition 上，只驱动下方 .offset 的布局位移：
        // 与拖动/展开同构（placement-only，不重测子树、不改 backdrop 采样源、不新增 placeWithLayer 位移层）。
        // 三个进度只在布局 lambda 或绘制 lambda 内读取，组合期不读，动画期不触发重组。
        val enterFraction = transition.animateFloat(
            transitionSpec = { tween(240) },
            label = "sheetEnterSlide"
        ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
        val exitProgress = transition.animateFloat(
            transitionSpec = { tween(240) },
            label = "sheetExitSlide"
        ) { state -> if (state == EnterExitState.Visible) 0f else 1f }
        // 遮罩进场淡入 240ms（原来由根 fadeIn 承担），与面板进入位移、退出淡出统一，只在遮罩绘制期读取。
        val enterAlpha = transition.animateFloat(
            transitionSpec = { tween(240) },
            label = "sheetScrimEnter"
        ) { state -> if (state == EnterExitState.Visible) 1f else 0f }
        LaunchedEffect(visibility.targetState) { if (visibility.targetState) focus.requestFocus() }
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val maxHeightPx = with(density) { maxHeight.toPx() }
            val safe = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal).asPaddingValues()
            LaunchedEffect(maxHeight) { availableHeight = maxHeightPx }
            val collapsedHeight = (maxHeight - safe.calculateTopPadding() - 12.dp).coerceAtLeast(48.dp) * maxHeightFraction
            val expandedHeight = if (expandable && expandedTopInset != Dp.Unspecified)
                (maxHeight - expandedTopInset).coerceAtLeast(48.dp) else collapsedHeight
            // 面板高度只有两个值：折叠态按内容自适应，首次手势定型后恒为 expandedHeight。
            // 跟手的 0→limit 全由合成层 translationY 表达，绝不逐帧改 heightIn：
            // 布局与 backdrop 采样源整段手势不变，这是消除逐帧卡顿的关键。
            val growing = expandable && pinned
            val panelTarget = if (growing) expandedHeight else 0.dp
            val panelMin = if (growing) panelTarget else 0.dp
            val panelMax = if (growing) panelTarget else collapsedHeight
            Box(Modifier.fillMaxSize()
                .drawBehind {
                    val drag = (1f - offset / panelHeight).coerceIn(0f, 1f)
                    // 进场由 enterAlpha 淡入（240ms），退场由 exitProgress 淡出（240ms，与面板位移同源），
                    // 只在绘制期读状态：拖动/回弹/进出都不重组遮罩。
                    val enter = if (visibility.targetState) enterAlpha.value.coerceIn(0f, 1f) else 1f
                    val exit = if (!visibility.targetState) (1f - exitProgress.value).coerceIn(0f, 1f) else 1f
                    drawRect(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.38f * drag * enter * exit))
                }
                // 只在面板目标可见时挂点击节点：退出期整个 clickable 撤掉（而不是 enabled=false），
                // 不残留会消费 down 的 pointerInput 节点（Compose 1.10 的 disabled clickable 仍会
                // awaitFirstDown().consume()），触摸直接穿透到下层内容，关闭动画期间即可滑底层列表。
                .then(if (dismissEnabled && visibility.targetState) Modifier.clickable(interactionSource = null,
                    indication = null, onClickLabel = "关闭弹窗") { dismiss() } else Modifier)
                .testTag("modal-scrim"))
            Column(Modifier.align(Alignment.BottomCenter).padding(start = safe.calculateLeftPadding(LayoutDirection.Ltr), end = safe.calculateRightPadding(LayoutDirection.Ltr))
                .widthIn(max = 600.dp).fillMaxWidth()
                .heightIn(min = panelMin, max = panelMax)
                .then(if (animateContentHeight && !growing) Modifier.animateContentSize(spring(stiffness = Spring.StiffnessMediumLow)) else Modifier)
                // 进入行程、展开行程与关闭/归位行程统一在 layout phase 提交位移：
                // graphicsLayer 在 draw phase 生效，而列表 item 在 layout phase measure，
                // 到顶交接帧会出现「面板先到顶、列表晚一帧才动」的可见延迟；合并为同一个
                // .offset 后同帧呈现，且 placement 不重新 measure 子树、不改 backdrop 采样源。
                // 进入不再走 animateEnterExit 的 placeWithLayer 位移层：展开面板取样固定屏幕高度
                // （弹出期间高度变化不重取样），其它面板取进场首帧冻结的实测高度。
                .offset {
                    val lift = if (expandable && pinned) (expandLimitPx() - panelExpand).coerceAtLeast(0f) else 0f
                    // 退出行程取面板顶到容器下沿的实际剩余距离，折叠态不再多滑一整屏。
                    val travel = (panelHeight - offset - lift).coerceAtLeast(0f)
                    val exitLift = if (!visibility.targetState) exitProgress.value * travel else 0f
                    val enterTravel = if (expandable) maxHeightPx else enterTravelPx
                    val enterLift = if (visibility.targetState) (1f - enterFraction.value).coerceIn(0f, 1f) * enterTravel else 0f
                    IntOffset(0, (offset + lift + exitLift + enterLift).roundToInt())
                }
                .onSizeChanged { size ->
                    panelHeight = size.height.toFloat().coerceAtLeast(1f)
                    if (!expandable && enterTravelPx == 0f && size.height > 0) enterTravelPx = size.height.toFloat()
                    // 折叠态实测高度用于计算展开行程；一旦定型就不再跟随尺寸变化。
                    if (expandable && !pinned) restPanelPx = size.height.toFloat()
                }
                // backdrop 路径由 DrawBackdropNode 自带的 Offscreen+shape 裁切承担面板圆角；
                // 降级路径（无 backdrop）仍用 clip 保住圆角背景。
                // shadow = null：默认阴影本来就被裁在面板外不可见，关掉后每帧少录一层带 BlurMaskFilter 的离屏层。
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
                        // 与内容区嵌套滚动共用同一条规则：上滑撑开行程，
                        // 展开途中下滑先退回行程，退到折叠位置后才把余量转成下拉关闭。
                        // 此前反向量直接落到 drag()，offset>0 会让抬手的展开回弹条件失效，
                        // 行程留在半开位置、面板卡在中间高度。
                        if (expandable && offset <= 0f && partiallyExpanded()) {
                            // 方向反转时清掉上一次下滑的累计量，避免抬手后误判为下滑关闭
                            if (delta < 0f) downDrag = 0f
                            val retracted = -dragExpand(-delta)
                            val rest = delta - retracted
                            if (rest > 0f) drag(rest)
                        } else {
                            if (fullyExpanded()) {
                                if (delta > 0f) downDrag += delta
                                else if (delta < 0f) downDrag = 0f
                            }
                            // 折叠态上滑撑开行程；到顶与展开态仍走 drag()，下滑直关语义不变
                            if (expandable && offset <= 0f && delta < 0f) dragExpand(-delta)
                            else drag(delta)
                        }
                    }, Orientation.Vertical, enabled = dismissEnabled,
                        onDragStarted = { settling?.cancel(); expandJob?.cancel(); expandJob = null },
                        onDragStopped = { velocity ->
                            if (fullyExpanded()) {
                                if (downDrag > 0f) settleExpandedDismiss() else settle(velocity)
                            } else if (expandable && offset <= 0f && panelExpand > 0f) settleExpand()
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
