# Agent Note: 回复面板展开高度连续性与加载高度过渡

Status: implemented

## Problem

[可展开底部面板](../feature/2026-10-10-coolapk-sheets.md)在真机上出现两个问题。其一，折叠态上滑展开时面板会瞬间跳到导航栏下方、没有动画，停留片刻又自行退回原高度，即使手指仍按在屏幕上。其二，回复面板刚打开、评论尚在加载时，占位与加载完成两种内容的面板高度会跳变。

## Decision

展开高度改为单一来源：拖动与动画都只写 `panelExpand`，面板目标高度恒为 `expandStart + panelExpand`，不再有 `expanded && expandJob == null ? expandedHeight : ...` 的第二条路径。展开完成标记 `expanded=true` 移到补间动画真正结束之后，避免动画刚启动就把高度切到 `expandedHeight`。

展开过程中 `panelMin` 与 `panelMax` 都等于 `panelTarget`，内容区的 `fill` 只由同一个 `growing` 标志驱动，内容无法再把面板撑到 `collapsedHeight`——这是原来「跳到导航栏下方」的直接原因。折叠态保持 `heightIn(max = collapsedHeight)` 与内容自适应。

`expandStart` 只在完全折叠态起手时记录：动画中途再次上滑时 `expandDrag` 已被 settle 清零，若重取动画中间高度作起点会产生突增。把手在动画中途被抓住时，`onDragStopped` 对未提交的 `panelExpand` 补一条回零动画，避免停在中间高度。展开态上滑时清掉 `downDrag`——内容区走 `onPreScroll`、把手走 `draggable` 的 delta 回调，两条路径对称；`onPostScroll` 只累计被面板真正消费的下滑量，避免方向反转后误判为下滑关闭。注意这是「方向反转即作废」，不是净位移抵消：下滑 50dp 后哪怕只上滑 1dp，`downDrag` 也归零，抬手不会关闭。

新增 `animateContentHeight`（默认关闭，仅[楼中楼回复面板](../feature/2026-10-10-nested-replies.md)开启），折叠静止态对面板启用 `Modifier.animateContentSize`，评论加载导致的高度变化有过渡；`growing` 时禁用，保证跟手零延迟。`LiquidModal` 透传该参数，其余面板行为不变。

真机又暴露一处：折叠态在**内容区**上滑只跟手一帧就回弹，而把手路径正常。原因是 `sheetFilling` 原来由 `growing` 驱动，拖动第一帧 `expandDrag > 0` 就把它翻成 true，于是在手势进行中同时移除外层 `verticalScroll`、把 `weight` 切成 `fill`、并让 `LocalSheetExpanded` 把 `LazyColumn` 从 `heightIn(max = 480.dp)` 切成 `fillMaxHeight()`。滚动容器的 modifier 树被重建，正在进行的嵌套滚动手势被打断，后续 move 不再进入 `onPreScroll`，`expandDrag` 停在首帧的小值，抬手不足 40dp 直接回弹。把手走独立 `draggable`，不依赖内容区滚动容器，故不受影响。

修复把 `sheetFilling` 改为只由 `expanded` 驱动——展开补间动画真正结束、手势早已停止后才切换内容区结构；折叠与拖动阶段结构保持原样。拖动中内容的跟随改由新增的 `LocalSheetExpandGrowth`（值为 `panelExpand` 的 Dp 形式）提供给 `LazyColumn`，`heightIn(max = 480.dp + expandGrowth)` 只改数值、不改 modifier 类型，因此不打断嵌套滚动。展开完成后 `expanded=true` 才切 `fillMaxHeight()`，此时面板高度已恒为 `expandedHeight`，首尾连续。该 Local 默认 `0.dp`，其余调用点不受影响。

**真机第二轮**又暴露三处，同源于面板高度被布局层、进入动画层、内容结构层三处同时驱动，一并修正：

1. 补间卡顿（一帧一帧）：`spring` 每帧写 `panelExpand` 会逐帧改 `heightIn`，使 Column 与 LazyColumn 每帧重新测量，`drawBackdrop` 的 blur/lens 按新尺寸每帧重采样。改为 `settleExpand` 判定展开时把 `panelExpand` 一次性置为 `expandLimit()`（面板高度立刻到终值 `expandedHeight`），同帧用 `graphicsLayer { translationY = limit - previous }` 把面板下推等量差值补回视觉位置，spring 只把该合成层位移归零。合成层变换不触发 measure/layout、backdrop 内容不重绘，只做位移，消除了逐帧重测。`LocalSheetExpandGrowth` 改用 `compositionLocalOf`，每帧变化只通知真正读取它的内容区，把手/标题/按钮不再被广播失效。`growing` 不再看 `expandDrag`，只由 `expanded || panelExpand > 0f` 驱动，避免进入动画期间手势量已累积但高度未变时 `panelTarget` 被压成 0。
2. 弹出中上滑导致重播：`slideInVertically { it }` 的位移量取自面板当前高度，弹出动画期间上滑展开会改变高度、令进入动画重新取样，表现为窗口重新从底部滑入。可展开面板的 enter/exit 位移改用固定的 `maxHeight`（BoxWithConstraints 的屏幕高度，不随面板变化），其他面板保持 `{ it }`。双保险：`visibility.isIdle == false` 时 `dragExpand` 只累积 `expandDrag` 不改高度，`isIdle` 转 true 时清零该累积量——动画期间的手势不改变高度，也不会在动画结束后突然展开。
3. 到顶切换延迟：`expanded=true` 从补间动画 `onEnd` 提前到 `settleExpand` 判定成功时（此时内容已按最终高度布局，结构切换与合成层动画同帧完成、不跳变）；`onPreScroll` 的展开拦截加 `panelExpand < expandLimit()` 条件，到顶后上滑不再被全量消费，直接透传给内容区，手指不离屏即可滚动列表。展开补间被把手打断时，`onDragStarted` 为残留的 `translationY` 补一条归零动画，避免停在"高度已到终值但视觉仍被下推"的中间态。

## Existing note audit

检索 expandable、回复面板、高度、动画：[可展开底部面板](../feature/2026-10-10-coolapk-sheets.md)记录了手势契约，本篇收窄其高度驱动方式，保留 40dp 阈值与展开态直关语义；[楼中楼](../feature/2026-10-10-nested-replies.md)记录面板接线，本篇补充一个启用参数。无过时或完全重复的提案。

## Alternatives considered

- 保留 `expanded` 分支，仅在动画开始前延迟设置标记：仍有两条高度来源，动画与布局存在时序窗口，放弃。
- 用 `animateContentSize` 覆盖展开全过程：跟手会被弹簧插值拖慢，放弃，只在折叠静止态启用。
- 让加载态与完成态固定等高：会改变短回复列表的尺寸语义，放弃。
- 内容区上滑不跟手时继续用 `growing` 驱动 `sheetFilling`，只延后 `fillMaxHeight` 的切换：外层 `verticalScroll` 与 `weight(fill)` 仍在手势中被移除，嵌套滚动仍会中断，放弃。
- 把内容区上滑改成顶层 `pointerInput` 拦截以绕开嵌套滚动：需与把手 `draggable`、`LazyColumn` 滚动三方竞争手势，副作用大，放弃。
- 补间动画继续逐帧改 `heightIn`，只换更缓的 spring 或 tween：每帧 measure/layout 与 backdrop 重采样的成本不变，卡顿依旧，放弃。
- 进入动画期间直接忽略上滑手势：会丢失用户明确的展开意图，改为只累积手势量、动画结束后再决定是否响应，兼顾不改高度与意图不突兀。
- 展开标记仍等动画结束才置位，仅靠 `onPreScroll` 放行上滑：`expanded=false` 时内容区未切 `fillMaxHeight`，LazyColumn 仍是 `heightIn(max=480+growth)`，到顶后的滚动范围与展开态不一致，放弃。

## Consequences

`animateContentHeight` 默认关闭，只有回复面板受影响；所有其他 `CommunitySheet` 的高度与手势行为不变。高度从单一值驱动后，展开终点仍严格等于 `expandedHeight`（`expandStart + (availableHeight - expandedInsetPx - expandStart)`），首尾连续。本机没有 JDK 17 与 Android SDK，未执行编译与真机回归；语法平衡与 `git diff --check` 通过，编译由 CI、手感由真机确认。

## Testing

待执行：折叠态在把手和内容区两处上滑都能连续跟手展开、内容区上滑不再只动一帧就回弹、按住在屏幕上不回退、松手未达阈值回弹、展开态列表到顶下滑直关、把手在动画中途介入后高度归位、回复加载前后高度有过渡；上滑到顶的补间全程流畅无逐帧顿挫、弹出动画期间上滑不重播、到顶后手指不离屏可立即滚动内容且无延迟；`SheetGestureUiTest` 与 `NestedReplyUiTest` 回归。
