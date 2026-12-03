# Agent Note: 回复面板展开高度连续性与加载高度过渡

Status: implemented

## Problem

[可展开底部面板](../feature/2026-10-10-coolapk-sheets.md)在真机上出现两个问题。其一，折叠态上滑展开时面板会瞬间跳到导航栏下方、没有动画，停留片刻又自行退回原高度，即使手指仍按在屏幕上。其二，回复面板刚打开、评论尚在加载时，占位与加载完成两种内容的面板高度会跳变。

## Decision

展开高度改为单一来源：拖动与动画都只写 `panelExpand`，面板目标高度恒为 `expandStart + panelExpand`，不再有 `expanded && expandJob == null ? expandedHeight : ...` 的第二条路径。展开完成标记 `expanded=true` 移到补间动画真正结束之后，避免动画刚启动就把高度切到 `expandedHeight`。

展开过程中 `panelMin` 与 `panelMax` 都等于 `panelTarget`，内容区的 `fill` 只由同一个 `growing` 标志驱动，内容无法再把面板撑到 `collapsedHeight`——这是原来「跳到导航栏下方」的直接原因。折叠态保持 `heightIn(max = collapsedHeight)` 与内容自适应。

`expandStart` 只在完全折叠态起手时记录：动画中途再次上滑时 `expandDrag` 已被 settle 清零，若重取动画中间高度作起点会产生突增。把手在动画中途被抓住时，`onDragStopped` 对未提交的 `panelExpand` 补一条回零动画，避免停在中间高度。展开态上滑时清掉 `downDrag`——内容区走 `onPreScroll`、把手走 `draggable` 的 delta 回调，两条路径对称；`onPostScroll` 只累计被面板真正消费的下滑量，避免方向反转后误判为下滑关闭。注意这是「方向反转即作废」，不是净位移抵消：下滑 50dp 后哪怕只上滑 1dp，`downDrag` 也归零，抬手不会关闭。

新增 `animateContentHeight`（默认关闭，仅[楼中楼回复面板](../feature/2026-10-10-nested-replies.md)开启），折叠静止态对面板启用 `Modifier.animateContentSize`，评论加载导致的高度变化有过渡；`growing` 时禁用，保证跟手零延迟。`LiquidModal` 透传该参数，其余面板行为不变。

## Existing note audit

检索 expandable、回复面板、高度、动画：[可展开底部面板](../feature/2026-10-10-coolapk-sheets.md)记录了手势契约，本篇收窄其高度驱动方式，保留 40dp 阈值与展开态直关语义；[楼中楼](../feature/2026-10-10-nested-replies.md)记录面板接线，本篇补充一个启用参数。无过时或完全重复的提案。

## Alternatives considered

- 保留 `expanded` 分支，仅在动画开始前延迟设置标记：仍有两条高度来源，动画与布局存在时序窗口，放弃。
- 用 `animateContentSize` 覆盖展开全过程：跟手会被弹簧插值拖慢，放弃，只在折叠静止态启用。
- 让加载态与完成态固定等高：会改变短回复列表的尺寸语义，放弃。

## Consequences

`animateContentHeight` 默认关闭，只有回复面板受影响；所有其他 `CommunitySheet` 的高度与手势行为不变。高度从单一值驱动后，展开终点仍严格等于 `expandedHeight`（`expandStart + (availableHeight - expandedInsetPx - expandStart)`），首尾连续。本机没有 JDK 17 与 Android SDK，未执行编译与真机回归；语法平衡与 `git diff --check` 通过，编译由 CI、手感由真机确认。

## Testing

待执行：折叠态上滑展开全程平滑无跳变、按住在屏幕上不回退、松手未达阈值回弹、展开态列表到顶下滑直关、把手在动画中途介入后高度归位、回复加载前后高度有过渡；`SheetGestureUiTest` 与 `NestedReplyUiTest` 回归。
