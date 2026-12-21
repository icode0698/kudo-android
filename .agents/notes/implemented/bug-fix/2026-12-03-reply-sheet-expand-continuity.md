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

**真机第三轮**指出第 1、3 条的解法本身带来新手感问题，改动保留前两轮的手势契约，只重构高度驱动与位移记账：

4. 抬手后窗口先往下跳一点再继续动画：第 1 条的合成层补偿把 `translationY = limit - previous` 施加在**整块面板**（含背景与边框）上，若用户刚过 40dp 阈值就松手，差值可达数百 dp，面板底部被推出屏幕，spring 归零时就表现为"掉下去再飞回来"。改为拆出 `panelVisualExpand`：内容高度 `panelExpand` 仍在判定成功时一次性到终值（LazyColumn 只重测一次，保住补间流畅），面板 `heightIn` 改由 `panelVisualExpand` 用 spring 从当前值平滑追到终值。移除 `expandLayerOffset`、`graphicsLayer` 与 `onDragStarted` 的归零分支。面板长高时内容高度已是终值、底部对齐，超出面板顶部的部分由 `.clip(panelShape)` 裁切，视觉上变成"面板长高、内容从裁切区逐段露出"，不再有反向位移。回弹路径 `animatePanel` 让两个高度同步回收，避免内容与面板错位。
5. 到顶后切换滚内容仍有延迟：第 3 条虽然放了行条件，但 `onPreScroll` 仍返回 `Offset(0, available.y)` 全量消费，而 `panelExpand` 被 `coerceIn` 截断在 `expandLimit()`，到顶那一帧的多余位移被吃掉，要等下一帧才透传。`dragExpand` 改为返回本次真正消费的上滑量（`panelExpand` 的增量），`onPreScroll` 返回 `Offset(0, -consumed)`，剩余位移当帧交给内容区；`dragExpand` 在 `panelExpand >= expandLimit()` 时立即置 `expanded=true` 并清零 `expandDrag`，父级下一帧不再拦截，fling 也直接透传。配套去掉内容区结构切换：`CommunitySheet` 的内容 Column 固定 `weight(1f, fill=false) + verticalScroll`，`TopicScreen` 的 LazyColumn 固定 `heightIn(max = 480.dp + expandGrowth)`，到顶不再切 `fillMaxHeight()`——否则手势中重建滚动容器会复现第一轮"上滑只跟手一帧就回弹"。进入动画未结束仍返回全量 delta（冻结内容区），保持第 2 条语义。

**真机第四轮**：第 4 条解耦仍留下"跟手前 40dp 逐帧卡顿"与"弹入时上滑窗口重播"，根因是**跟手阶段仍在逐帧改布局高度**。改为面板高度定型 + 纯合成层跟手，第三、四条中逐帧改 `heightIn` / `panelVisualExpand` 的实现被本条取代：

6. 跟手前 40dp 逐帧卡顿：`dragExpand` 每帧写 `panelExpand`，`panelTarget` 每帧改 `heightIn`，导致 Column/LazyColumn 每帧重新 measure、`drawBackdrop` 按新尺寸每帧重采样，`LocalSheetExpandGrowth` 每帧变又让 LazyColumn 每帧重组。改为**面板高度只有两个值**：折叠态按内容自适应（`panelMin=0, panelMax=collapsedHeight`），首次上滑时由 `onSizeChanged` 的实测折叠高度 `restPanelPx` 算出行程 `expandLimitPx = availableHeight - expandedInsetPx - restPanelPx`，置 `pinned=true` 后面板高度恒为 `expandedHeight`。展开行程 `panelExpand`（0→limit）只驱动 `graphicsLayer { translationY = expandLimitPx - panelExpand }`——合成层平移不改布局、不重采样 backdrop。面板 BottomCenter 对齐，上移行程等于顶部上移量、底部被推出屏幕由系统裁切；到顶 translationY=0 时底部导航区回到屏内。`LocalSheetExpandGrowth` 在定型时一次给到终值，LazyColumn 只重测一次。`animatePanel` 回弹也只补间合成层位移。
7. 弹入时上滑窗口重播：根因是 `settleExpand()` 的三个调用点（`onPreFling`/`onPostFling`/把手 `onDragStopped`）缺少 `visibility.isIdle` 判断——进入动画 240ms 内上滑并抬手，fling 绕过 `dragExpand` 的保护提交展开，slideIn 重新取样表现为"从底部重新弹出"。在 `settleExpand()` 开头补 `if (!visibility.isIdle) { expandDrag = 0f; return }`，与 `dragExpand` 的保护对齐。
8. 到顶切换延迟再收紧：判定从 `panelExpand >= expandLimitPx` 提前到 `>= expandLimitPx - 16.dp`，提前置 `expanded=true` 交还滚动权，剩余距离由 spring 在合成层补完，列表当帧即可滚动。
9. 回复少时展开到顶、在非内容区滑动窗口无响应：展开态面板高度恒为 `expandedHeight`，但内容 Column 是 `weight(1f, fill=false)`，只按内容高度测量。回复少时内容高度远小于面板，底部留白落在内容 Column 之外、不属于 `verticalScroll`，该区域滑动不派发 nested scroll，而展开态下滑关闭完全依赖面板 `onPostScroll` 收到的剩余位移，故窗口不动（把手区因独立 `draggable` 仍响应，正好解释"非内容区"）。改为 `weight(1f, fill = expandable && pinned)`：展开定型后内容 Column 填满面板剩余空间，留白纳入 scrollable 区域即可派发事件。`fill` 只随 `pinned` 一次性切换，与面板高度定型同帧、此时 `growing=true` 使 `animateContentSize` 已移除，无额外动画；子项仍从顶部排布、`LazyColumn` 的 `heightIn(max=480+growth)` 只设上限、回复少时按内容高度测量，"已显示全部回复"不会跳到底部。折叠态与其他非 `expandable` 弹窗（`pinned` 恒 false）不受影响。

**真机第六轮**：第 8 条的「提前 16dp 交还 + spring 补完」在「首次展开到顶后继续上滑」时仍留一小段停顿，而「到顶 → 下滑 → 上滑归位 → 继续上滑」没有延迟。根因是提前置位让 `panelExpand` 永远走不到 `coerceIn` 的截断分支：阈值帧 `dragExpand` 返回整帧 delta、余量为 0，此后 `expanded=true` 使该函数不再被调用，spring 又在列表开始滚动后让面板继续自行上移最多 16dp。第 8 条的实现被本条取代：

10. 首次到顶后列表切换停顿：删掉 `earlyCommitPx` 与 spring 补完，到顶判定收回到 `panelExpand >= expandLimitPx()`。到顶帧 `panelExpand` 被 `coerceIn(0f, limit)` 截断，`dragExpand` 返回的消费量小于本帧 delta，`onPreScroll` 把剩余位移当帧透传内容区；同帧置 `expanded=true` 让父级下一帧起零消费，`translationY` 立即归零、面板不再有后台位移。这与「下滑后归位」路径（`drag()` 因 `offset` 归零被 `coerceIn` 截断、剩余当帧透传）完全同构。抬手展开仍走 `settleExpand() → animatePanel()` 的 spring，未达阈值回弹也仍走 `animatePanel`，这两条路径的手感不变。

**真机第七轮**：第 10 条让余量当帧透传后，首次上滑到顶的「些许延迟」仍未消除，而「到顶→下滑→归位→继续上滑」始终无延迟。两条路径的钳位数学原本就相同，差别只在交接帧的附带写入：旧 `dragExpand` 在 `panelExpand` 截断到 `expandLimitPx()` 的同一帧还写 `expanded=true`、`expandDrag=0f`、取消 `expandJob`，而 `drag()` 归零路径只写 `offset` 一个浮点。第 8 条的 spring 补完已由第 10 条删除，但交接帧的消费者身份切换仍在。

11. 首次上滑与归位路径统一为同一状态机：删除 `expanded`、`expandDrag` 两个状态，改为从行程派生的 `fullyExpanded() = pinned && panelExpand >= expandLimitPx()`。`dragExpand` 收敛为单浮点钳位（进入动画期间冻结内容区且零写入），交接帧只写 `panelExpand`，不再翻标志、不再清手势累计、不再起 spring。`onPreScroll` 的展开条件去掉 `!expanded`，到顶后由 `panelExpand < expandLimitPx()` 自然失效，下一帧直接返回 `Offset.Zero`，与 `offset` 归零后的路径完全同构。抬手阈值改为 `panelExpand - expandStart >= 40dp`，`expandStart` 只在首帧记录一次；`settleExpand` 在行程已满时直接返回，让 fling 原样透传内容区。`fullyExpanded()` 与「到顶」分离，保证面板被拖离顶部时仍按展开态累计 `downDrag`、保留 40dp 下滑关闭语义。`growing` 简化为 `expandable && pinned`；`graphicsLayer`、`LocalSheetExpandGrowth`、`weight(fill)`、`animateContentHeight` 全部不动，保住第四至六轮的防卡顿成果。

**真机第八轮**：第 11 条把两条路径的钳位与状态写入统一后，首次上滑到顶仍有「些许延迟」。重新核对派发链发现被前七轮忽略的结构差异：展开行程由 `graphicsLayer { translationY }` 表达，位移在 **draw phase** 提交，不需要 measure；关闭/归位行程由 `.offset { IntOffset }` 表达，位移在 **layout phase** 提交；而列表 item 的滚动同样在 layout phase measure。交接帧 `panelExpand` 截断到 limit 时，面板的 draw-phase 位移当帧生效、列表却要等下一次 layout 才 measure 出新位置，因此肉眼看到「面板先到顶、列表晚一帧才接续」。「到顶→下滑→归位→上滑」路径里面板 `.offset` 与列表同处 layout phase，天然同帧，这才是它无延迟的真正原因——不是状态写入更少。

12. 展开行程的视觉位移合并进 layout phase：删除 `graphicsLayer`，把 `offset`（关闭行程）与 `expandLimitPx() - panelExpand`（展开行程）合并为同一个 `.offset { IntOffset(0, offset + lift) }`。面板到顶与列表滚动在同一 layout pass 提交，交接帧不再有空档。`.offset` 只改 placement，不重新 measure 子树、不改 backdrop 采样源，第 36 行的逐帧卡顿根因（`heightIn` 每帧变化 + backdrop 重采样）不会复发；代价是位移取整到像素，与既有关闭行程一致。`LocalSheetExpandGrowth`、`weight(fill)`、`animateEnterExit` 与全部手势状态机保持不变。

**真机第九轮**：第 12 条仍未消除「首次上滑到顶」停顿，而「到顶→下滑→归位→再上滑」始终丝滑。第 1~12 轮全部聚焦状态标志与位移相位，但两条路径存在一处从未处理的结构差异：`pinned` 原在**首次上滑第一帧**才置 true，同一帧一次性触发三处 measure —— 面板 `heightIn` 从折叠自适应切到 `expandedHeight`、内容 Column `weight(fill)` 从 false 切 true、`LocalSheetExpandGrowth` 从 0 跳到 `expandLimitPx()`（LazyColumn 高度上限随之跳增）。归位路径里 `pinned` 早已为 true，这三处布局在首次上滑时就已定型，所以丝滑。停顿来自交接帧附带的布局重测，不是状态写入或绘制相位。

13. 几何定型提前到进入动画结束后的静止帧：新增 `LaunchedEffect(expandable, visibility.isIdle, visibility.targetState, restPanelPx)`，在 `isIdle && targetState && restPanelPx > 0` 时把 `pinned` 置 true、`expandStart` 清零；`dragExpand` 内的首次定型分支删除，改为 `if (!pinned) return delta` 防御（进入动画未 idle 时同样冻结）。从此首次上滑与归位后再上滑面对的是同一套已定型布局：面板高恒 `expandedHeight`、`weight(fill)=true`、LazyColumn 上限恒 `480.dp + expandGrowth`，交接帧不再有 `heightIn` 重测。折叠视觉逐像素不变：面板高度变 `expandedHeight` 的同时 `.offset` 补上 `expandLimitPx()`，顶部仍停在 `maxHeight - restPanelPx`。第 2 轮的固定 `maxHeight` 进入取样、第 4~6 轮的纯位移跟手、40dp 阈值、把手通道、关闭行程全部不动。新增 `expandableSheetPinsGeometryWhileIdleBeforeFirstGesture`：断言首个手势前 `LocalSheetExpandGrowth` 已给到终值（>0）且面板位置不因定型跳动，覆盖第 13 条的结构前提。

14. 进出场时长对齐：把退出动画的面板 `slideOutVertically` 从 180ms 提到 240ms、scrim `fadeOut` 从 160ms 提到 180ms，与进入侧面板 240ms / scrim 180ms 一致。四段时长均源自 fork 基线 `d9a1c65c`（本文件诞生提交），本项目此前只改过第 2 条的 `maxHeight` 取样、未动时长；这是首次调整时长数值。位移取样 `{ if (expandable) maxHeight else it }`、几何定型、`visibility.isIdle` 保护、40dp 阈值、全部手势与滚动交接状态机均不改，只影响关闭过程观感。非 expandable 面板同样吃到新时长（原来也走这两个 spec），普通居中弹窗 `LiquidModal` 的 180/140 不受影响。同时更正[弹窗压暗](../bug-fix/2026-12-04-topic-action-icons-dimmed-by-modal.md)笔记第 9 行的 `fadeOut(160)` 旧值。

**原作者 review（PR #15）**：合入前作者逐条 review 出四点，均在本地代码中成立。第 13 条「进入动画结束后定型」的结构前提被第 17 条推翻：

15. `testTag` 缺 import：`SheetGestureUiTest` 三处 `Modifier.testTag()` 用了 `androidx.compose.ui.platform.testTag`，但文件只 import 了 `androidx.compose.ui.test.*`，`:app:compileDebugAndroidTestKotlin` 必然失败。常规 CI 只跑 `:app:assembleDebug`、不编译 androidTest，所以红灯一直被掩盖。补 import 即可，无行为变化。

16. 展开途中反向拖动停在半开：把手 `draggable` 只在 `delta < 0` 时进 `dragExpand`，正 delta 直接落到 `drag()`，于是 `panelExpand` 留在中途、`offset > 0`；抬手时 `onDragStopped` 的 `offset <= 0f` 门槛挡住 `settleExpand()`，只回弹 `offset`，面板永久停在半开高度。内容区 `onPostScroll` 同构：列表已在顶部时下拉只走 `drag()`。两条路径统一为「行程没到顶时下拉先退回行程，退到折叠位置后才把余量转成下拉关闭/关闭累计」，`dragExpand` 签名改为可正可负的行程量（正撑开、负退回）。仍完全展开时**不**退回行程，继续走 `downDrag` 累计，保住「展开态下滑直关」语义。下降方向的 fling 也从按 40dp 阈值续展开改为直接收回折叠，避免「刚往回拖、抬手又弹回展开」。

17. 延迟加载的折叠高度被锁死：第 13 条在 `visibility.isIdle` 的静止帧就置 `pinned`，同时把 `animateContentSize` 摘掉、面板高度固定为 `expandedHeight`。回复若在入场动画之后才返回，折叠高度就停在占位内容的高度，后续 `onSizeChanged` 因 `pinned` 不再更新 `restPanelPx`，面板再也长不高。定型时点改到**首次手势当帧**（`dragExpand` 内 `if (!pinned && restPanelPx > 0f) pinned = true`），此前折叠态继续按内容自适应、`animateContentSize` 保持启用。定型仍在进入动画之后，`slideIn` 按 `maxHeight` 取样不会重播；且定型帧的 `lift = expandLimitPx()` 恰好抵消新高度，折叠视觉逐像素不变。代价是首次手势那一帧多一次 measure，换来的是折叠高度始终跟得上晚到的内容。

18. 到顶交接读到陈旧 inset：`expandedInsetPx` 是普通 `Float`，`nestedScroll` 对象用 `remember(density)` 只创建一次，创建时（`TopicScreen.headerInset` 还是 `Dp.Unspecified`）把 0 捕获进闭包。顶栏测量完、布局已按新 inset 停到顶栏下方后，`onPreScroll` 仍按旧上限继续吃上滑，面板看起来到顶、列表还要再滑约一个顶栏高度才开始动——这才是第 1~14 轮都没消除的「到顶停顿」的真正来源，不是状态写入或绘制相位。改为 `by rememberUpdatedState(...)`，布局、把手、嵌套滚动都经同一个 `expandLimitPx()` 读最新值，连接对象仍只创建一次、不重建。回归用例先以 `Dp.Unspecified` 组合、再更新 inset，逐步 10dp 慢拖到顶，抬手前断言「面板停在顶栏下方」且「到顶后两步内列表已开始滚动」。

在可展开面板中，列表松手时由 `onPreFling` 选定展开、回折叠或关闭，`onPostFling` 不再对同一次松手重新选定目标。向下松手已经在前置回调消费完速度，后置回调收到的 0 无法表达原方向，按 40dp 重新判断会覆盖回折叠动画。

展开过程中保留已测量的高度。面板回到完全折叠且拖动或回弹已结束时解除定型，恢复按内容测量。仅在首次手势前允许自适应会把加载占位高度保留到面板关闭，用户在加载时轻滑并回弹也会触发。回归用例覆盖行程仍超过 40dp 时向下松手，以及未达阈值回到折叠后再收到回复。

**阈值拆分（20dp / 40dp）**：原先展开提交与到顶后下滑关闭共用一个 `gestureThreshold = 40.dp`。为让上滑更容易起手，常量拆为两个：`expandThreshold = 20.dp` 只用于 `settleExpand` 的 `panelExpand >= expandThreshold`，`dismissThreshold = 40.dp` 保留给 `settleExpandedDismiss` 的 `downDrag >= dismissThreshold`。到顶判定 `fullyExpanded()` 与 `dragExpand` 的钳位逻辑不含阈值，不受影响；把手与内容区共用同一组常量，两条通道同步生效。`SheetGestureUiTest` 中依赖 24dp 上拖「未达阈值」的用例改为 16dp，并新增 `expandableSheetExpandThresholdIsTwentyDp`（16dp 上拖回弹、48dp 上拖展开）与 `expandableSheetExpandedDismissThresholdRemainsFortyDp`（到顶后下滑 24dp 回弹、超过 40dp 关闭）。

**真机第十轮（退出动画位移通道）**：折叠态与展开态下滑松手关闭都表现为逐帧跳步、帧率不足，三种玻璃材质均有、且只在松手后出现，拖动与上滑过程流畅。折叠态同样出现排除了「`pinned` 整屏高面板」「展开态 LazyColumn 重排」这类只属于展开态的原因；拖动时 `drawBackdrop` 的 blur/lens 在每帧同样按新位置重采样（`DrawBackdropNode` 每次 draw 都重录 backdrop 层并挂 `RenderEffect`，`layoutCoordinates` 为 `neverEqualPolicy` 状态），拖动流畅说明退出多出来的开销不是 RenderEffect 本身，而是退出独有的路径差异：① 退出位移走 `animateEnterExit(slideOutVertically)` 的 `placeWithLayer` 位移层，而拖动/展开走 `.offset{}` 的布局 placement 通道，退出是唯一没走这条通道的动画；② 外层 `AnimatedVisibility` 的 `fadeOut(180)` 把整屏（含面板）包进 alpha 层，面板在 180ms 内跟着整体淡出；③ `drawBackdrop` 默认的 `Shadow.Default`/`Highlight.Default` 各建独立 `GraphicsLayer` 并在每帧重录（其中默认阴影被外层 `.clip(panelShape)` 裁掉，实际不可见）；④ 退出位移取样对可展开面板固定取 `maxHeight` 整屏高，折叠态也滑一整屏，240ms 内每帧步长可达数百 px，折叠态约 55% 进度就出屏。

沿用第 6、12 条留下的手法——几何定型后位移统一由 `.offset{}` 的 layout placement 表达，不逐帧改尺寸、不新增位移层：删掉 `animateEnterExit` 的 `exit`（只留 `enter = slideInVertically(240)`，取样仍按第 2 条固定 `maxHeight`），在 `AnimatedVisibility` 内容作用域用 `transition.animateFloat(tween(240)) { state -> if (state == EnterExitState.Visible) 0f else 1f }`（`AnimatedVisibility` 作用域里的 `transition` 是 `Transition<EnterExitState>`；首次提交误写成 Boolean 判断，CI 编译报错后已更正） 取 `exitProgress`，在 `.offset{}` 内叠加 `exitLift = if (!visibility.targetState) exitProgress.value * travel else 0f`，其中 `travel = (panelHeight - offset - lift).coerceAtLeast(0f)`（面板顶到容器下沿的实际剩余距离）。`exitProgress` 注册在 `AnimatedVisibility` 的同一个 `Transition` 上，退出总时长仍为 240ms（不会被 180ms 的 `fadeOut` 提前结束）；进入侧 `slideInVertically`、外层 `fadeIn/fadeOut(180)`、240ms 时长、手势状态机、`pinned`、阈值与 `LocalSheetExpandGrowth` 全部不变。组合期不读 `exitProgress`，只在 `.offset{}` 布局 lambda 内读，退出期不触发重组、不重测子树。本轮未做：去掉重复 `.clip(panelShape)` 与显式 `shadow = null`（Step 3，纯图层削减），以及去掉整屏 alpha 层让遮罩自淡出（Batch 2，会改变面板退场淡出观感），待真机验收结果再定。

**第十一轮（进场同通道 + 去整屏淡出层 + 精简绘制层）**：参考 FlClash（`prism_ui/snap_sheet.dart`）的 sheet 动效架构：位移只在 paint/layout 阶段提交、遮罩由绘制层按进度自绘、面板本身不套整屏 alpha、关闭带松手速度的弹簧。第十一轮先落地前三条结构项，弹簧（带初速度的退出）留作 Batch B 单独提交。具体改动：① 根 `AnimatedVisibility` 的 `enter = fadeIn(180)` / `exit = fadeOut(180)` 全改为 `EnterTransition.None` / `ExitTransition.None`，面板进出只位移不淡出；原来由根 `fadeIn` 承担的遮罩进场淡入改由 `transition.animateFloat(tween(180)) { if (it == EnterExitState.Visible) 1f else 0f }` 的 `enterAlpha` 在遮罩 `drawBehind` 里绘制，退出淡出用 `(1 - exitProgress)`（与位移同源、同 240ms）；`drag` 因子仍是 `(1 - offset / panelHeight).coerceIn(0f, 1f)`，拖动公式不变。② 遮罩从 `Box.background(...)` 改为 `Box.drawBehind { drawRect(...) }`，`offset`、`panelHeight`、`enterAlpha`、`exitProgress` 与 `visibility.targetState` 只在 draw lambda 内读取，拖动/回弹/进出不再重组整个 sheet 作用域；`clickable(enabled = dismissEnabled && visibility.targetState)` 让退出期间重复点遮罩不再触发第二次 `dismiss()`。③ 进入位移也并入 `.offset{}`：删除 `animateEnterExit(enter = slideInVertically(240))`，新增 `enterFraction = transition.animateFloat(tween(240)) { if (it == EnterExitState.Visible) 1f else 0f }`，布局位移叠加 `enterLift = if (visibility.targetState) (1 - enterFraction) * enterTravel else 0f`；`enterTravel` 对 `expandable` 仍取固定 `maxHeight`（与第 2 条一致，弹出期间高度变化不重取样），非展开面板在 `onSizeChanged` 首次测得高度时冻结进 `enterTravelPx`，之后内容晚到长高也不改行程；`AnimatedVisibility` 内容在完整退出后销毁重建，该状态随之归零，重新打开会按新高度重新取样。四条位移路径（拖动、展开、进入、退出）统一走同一条 placement 通道，`AnimatedVisibility` 内不再有任何 `placeWithLayer` 位移层或整屏 alpha 层。④ Step 3 减层：`drawBackdrop` 显式 `shadow = null`（默认阴影被裁在面板外不可见，关掉每帧少录一层带 `BlurMaskFilter` 的离屏层；`highlight` 保留默认）；删除无条件的 `.clip(panelShape)`，仅 `backdrop == null` 的降级分支保留 `clip` 出圆角（backdrop 路径由 `DrawBackdropNode` 自带 `Offscreen + clip + shape` 承担），删除 clip 与 `shadow = null` 必须同笔落地，否则原本被裁掉的阴影会变为可见。`SheetGestureUiTest` 新增 `enteringSheetSlidesUpInLayoutChannelWithFrozenTravel`（手动时钟进入期间面板高度不变、位置单调上移）、`scrimTapDuringExitDoesNotDismissAgain`（退出期重复点遮罩只 dismiss 一次）；`sheetStaysVisibleUntilExitSlideCompletes` 注释更新（总时长由注册在 Transition 的 240ms 进度决定，不再有 180ms 淡出）。退出时长、240ms 曲线、初始零速度与手势状态机不变。本轮未做：Batch B 带松手速度的临界阻尼弹簧退出（需要 `Animatable` 初速度注入与 Transition 挂载生命周期配合）。CI 仅编译 debug APK、不跑 androidTest；新增用例与进入动画观感需真机/后续仪器测试确认。

## Existing note audit

检索 expandable、回复面板、高度、动画：[可展开底部面板](../feature/2026-10-10-coolapk-sheets.md)记录了手势契约，本篇收窄其高度驱动方式，保留展开态直关语义（松手展开阈值现为 20dp、关闭阈值保持 40dp）；[楼中楼](../feature/2026-10-10-nested-replies.md)记录面板接线，本篇补充一个启用参数。第十轮退出动画、第十一轮进出通道与去层改动均就地续写本篇，未新建同主题笔记，也未发现被取代的旧笔记。无过时或完全重复的提案。

## Alternatives considered

- 保留 `expanded` 分支，仅在动画开始前延迟设置标记：仍有两条高度来源，动画与布局存在时序窗口，放弃。
- 用 `animateContentSize` 覆盖展开全过程：跟手会被弹簧插值拖慢，放弃，只在折叠静止态启用。
- 让加载态与完成态固定等高：会改变短回复列表的尺寸语义，放弃。
- 内容区上滑不跟手时继续用 `growing` 驱动 `sheetFilling`，只延后 `fillMaxHeight` 的切换：外层 `verticalScroll` 与 `weight(fill)` 仍在手势中被移除，嵌套滚动仍会中断，放弃。
- 把内容区上滑改成顶层 `pointerInput` 拦截以绕开嵌套滚动：需与把手 `draggable`、`LazyColumn` 滚动三方竞争手势，副作用大，放弃。
- 补间动画继续逐帧改 `heightIn`，只换更缓的 spring 或 tween：每帧 measure/layout 与 backdrop 重采样的成本不变，卡顿依旧，放弃。
- 进入动画期间直接忽略上滑手势：会丢失用户明确的展开意图，改为只累积手势量、动画结束后再决定是否响应，兼顾不改高度与意图不突兀。
- 展开标记等动画结束才置位、仅靠 `onPreScroll` 放行上滑：第二轮时 `expanded=false` 的内容区仍是 480dp 上限，与展开态滚动范围不一致；第三轮让内容区始终用 `heightIn(max=480+expandGrowth)` 且 `expandGrowth` 到顶即终值，该差异已消除，`expanded` 提前置位不再有副作用。
- 保留合成层补偿，只把 `translationY` 作用于内容区并把幅度限制在 48dp：背景依然瞬间跳到终值，内容下移后底部也会被面板裁切，两处跳感叠加，放弃。
- 回弹也让内容高度一次归零、只让面板高度 spring 回收：面板缩回过程中内容先消失、露出大片空白，视觉突兀，放弃，改为两个高度同步 spring。
- 继续逐帧改 `heightIn` 驱动面板、只换更缓的 spring：LazyColumn 每帧重测的成本不变，仍会卡顿；第四轮把面板高度定型为终值、整段行程改用合成层平移，彻底移除了重测源。
- 折叠态也固定为 `expandedHeight` 并用 translationY 下推到底部对齐：折叠态内容不足时面板会露出大片空白背景，破坏贴底自适应语义，放弃；只在首次上滑时定型，此前保持折叠态自适应。
- 保留 16dp 提前量，只把 spring 换成更短更硬的补间、或让阈值帧 `dragExpand` 返回 0：列表虽提前滚动，面板仍有与手势并行的后台位移，且少消费一帧会让跟手出现断点，放弃。
- 到顶帧把 `panelExpand` 直接 snap 到 `limit` 同时仍让父级消费整帧 delta：父级消费量可能超过 available，语义错误且列表当帧拿不到剩余位移，放弃。
- 保留第 13 条「入场动画结束即定型」，改为定型后继续用 `onSizeChanged` 跟踪折叠内容高度：定型后面板高度恒为 `expandedHeight`，`onSizeChanged` 报的就是这个终值，拿不到折叠内容高度，需要在内容区另做一次独立测量，成本高于把定型推迟到首次手势，放弃。
- 第 16 条改为「展开途中下拉直接关闭面板」：放开 40dp 阈值会让轻微的往回修正误触关闭，且与「展开态下滑直关」的既有语义冲突，放弃，只退回行程。
- 展开阈值改为 20dp 时两个阈值一起降：到顶后轻微回拖就会关闭，误触风险高，放弃，拆分常量让关闭阈值保持 40dp。
- 只改共用常量不改名、或只让 `settleExpand` 读 20dp 而常量仍叫 `gestureThreshold`：会让 40dp 常量名同时隐含两种语义，后续维护容易改错，放弃，拆为 `expandThreshold` 与 `dismissThreshold`。
- 第十轮退出位移仅调短时长或换更缓的曲线：位移层、整屏 alpha 层与整屏取样行程都不变，卡顿源仍在，放弃。
- 保留 `animateEnterExit(exit = slideOutVertically)` 只把取样改成 `panelHeight`：位移仍走 `placeWithLayer` 位移层，退出与拖动两条路径不对等，且外层整屏 alpha 层照旧，放弃。
- 退出位移改走 `graphicsLayer { translationY }`：回到 12-06 第 12 条之前的 draw phase 通道，与列表/`.offset` 的 layout phase 不同帧，到顶交接延迟可能复发，放弃，统一并入 `.offset{}`。
- 在组合期读取 `exitProgress` 再作为参数传给 `.offset`：每帧触发整棵面板重组，重蹈 `dd826551` 覆盖写法，放弃，只在 `.offset{}` 布局 lambda 内读。
- 只做通道切换而保留 `maxHeight` 取样（不改剩余距离）：折叠态整屏行程仍在，若真机仍跳步无法区分是通道还是行程问题；且两处同在 `.offset{}` 一行内，拆开只会多写一段临时代码，放弃拆分，合并为本次一笔提交。
- 用 `exitProgress` 在进入阶段也对称叠加：`animateFloat` 进入时会从 1→0 反向动画，与 `slideInVertically` 双重位移导致弹入变慢，放弃，以 `!visibility.targetState` 门控只在退出期生效。
- 同期顺手删重复 `.clip(panelShape)`、显式 `shadow = null` 或去掉外层整屏淡出自淡出遮罩：前两者属于纯图层削减（视觉需真机对照），后者改变面板退场淡出观感，都超出本轮最小范围，留待验收结果再定，放弃本轮同做。
- 第十一轮照搬 FlClash 拖动期间逐帧缩 sheet 高度到 detent：第 2、12 条已证明逐帧改穿过 `drawBackdrop` 的几何会让玻璃每帧重采样，FlClash 的 sheet 是纯色表面才扛得住，放弃，只借鉴其「位移单通道 + 遮罩绘制期自淡出 + 面板不淡出」。
- 第十一轮只给退出通道去层、进入侧保留 `fadeIn(180) + slideInVertically(240)`：进入仍给整屏玻璃子树套 alpha 层与位移层，进出不对称，真机复现同类抖动还得再来一轮，改为进入位移也并入 `.offset{}` 且撤掉根淡入。
- 进入位移取样逐帧跟随 `panelHeight`（等同旧 `slideInVertically { it }`）：内容加载/`animateContentSize` 期间行程会变化造成速度跳变，改为非展开面板进场首帧冻结、展开面板固定 `maxHeight`，与第 2 条规则一致。
- 保留根 `fadeOut`、只把 `exitProgress` 时长拉长到覆盖淡出：整屏 alpha 层仍在，每帧整屏离屏合成不消失，放弃。
- 用 `graphicsLayer { alpha }` 做遮罩淡出：额外引入一个合成层且仍需组合期读进度，改用 `drawBehind` 只在绘制期重绘遮罩矩形，组合与布局都不受影响。
- Step 3 先删 `.clip(panelShape)` 而暂留默认 `Shadow`：原本被外层 clip 裁掉的默认阴影会立刻显形（面板外一圈浑浊光晕），与「视觉无变化」目标冲突，必须 `shadow = null` 与删 clip 同笔落地，放弃分开做。
- 退出期遮罩只保留 `clickable(enabled = false)` 而不撤节点：Compose 1.10.5 的 `clickable` 在禁用时仍挂 `detectTapAndPress` 并消费首个 down，触摸无法到达下层，跟 FlClash 的 `IgnorePointer` 行为不一致，放弃。
- 退出期遮罩改 `pointerInput` 自己判断是否消费：需要额外节点与逻辑，且和「无节点即命中下层」的 Compose 语义重复，放弃。
- 为穿透而升级 Compose 使用 `enableUserInteraction`，或用快照/自绘遮罩替代 `AnimatedVisibility`：改动面远大于一行条件修饰符，且与退出动画无关，放弃。
- Batch B 用固定 520ms/580ms 的占位 tween 撑住 `AnimatedVisibility` 移除时机：实现最简单，但快甩真实弹簧约 378ms 已结束，不可见内容还要多挂 100~200ms，调用方依赖 `visibility.currentState` 的清理也被拖慢；改用同参数零速弹簧占位，时长与零速真实弹簧一致且是上界，放弃固定 tween。
- Batch B 把初速度塞进 `Transition.animateFloat` 的 `SpringSpec`：Compose 的 `SpringSpec` 没有 initialVelocity 入口（`initialVelocity` 只在 `Animatable.animateTo` 上），且 `transitionSpec` 每次过渡按 segment 重算而非持有速度状态，放弃，改用内容作用域 `Animatable`。
- Batch B 自写帧循环手动积分弹簧：要自己处理帧时钟、取消、tolerance 与 `Animatable` 重复造轮子，且难以与 Transition 移除时机对齐，放弃。
- 只对手势松手关闭用弹簧、遮罩/返回键仍保留 240ms tween：两套时长紧邻切换会让同一次关闭因触发方式不同速度突变，且方案明确「遮罩、返回键关闭为 0 速度」走同一弹簧，放弃。

## Consequences

`animateContentHeight` 默认关闭，只有回复面板受影响；所有其他 `CommunitySheet` 的高度与手势行为不变（`expandable=false` 时 `pinned` 恒 false、translationY 恒 0、内容 Column `fill=false`）。展开终点 translationY=0，面板高度恒 `expandedHeight` = `maxHeight - expandedTopInset`，首尾连续。展开态内容 Column 填满面板剩余空间（`fill = expandable && pinned`），回复少时底部提示仍在列表末尾而非沉底。`LocalSheetExpanded` 已移除（无消费方），`LocalSheetExpandGrowth` 保留但只在首次手势定型时给到终值；用户起手前 `pinned` 恒 false，面板按内容自适应、`animateContentSize` 保持启用，因此入场后才返回的回复能继续把折叠高度撑起来。折叠态底部横条是 `Spacer(Modifier.navigationBarsPadding())` 的手势条避让区——面板背景延伸到底、该段无内容，系统手势指示条绘制在最上层，属于有意设计，不是渲染错误，未改动。`earlyCommitPx` 与到顶 spring 补完已移除，`expanded`/`expandDrag` 也已移除，`expandJob` 只服务于抬手展开（`settleExpand`）、未达阈值回弹（把手 `onDragStopped`）和偏移回弹（`settle`）；连续手势全程面板位移完全跟手，不再有后台补间。第十轮后退出位移由 `.offset{}` 的 `exitLift = exitProgress * travel` 表达，`travel = (panelHeight - offset - lift).coerceAtLeast(0f)`：折叠态、展开态、半展开及已拖离起点（`offset>0`）的面板都按剩余距离滑出，非可展开面板在 `offset=0` 时与原 `slideOutVertically { it }` 等价，已拖动关闭时出屏更早（行程少了已拖走的 `offset`）。`exitProgress` 在进入阶段会从 1→0 反向跑满 240ms，由 `!visibility.targetState` 门控不参与视觉，进入总时长仍由 `slideInVertically(240)` 决定。退出中途若被重新打开（`targetState` 由 false 翻回 true），`exitLift` 立即归零，与反向 `slideInVertically` 叠加可能出现一次小幅回跳，属未处理的边缘场景；正常关闭后再次打开时内容重新组合，`exitProgress` 从 0 起步。本机没有 JDK 17 与 Android SDK，未执行编译与真机回归；`git diff --check` 通过，编译由 CI、手感由真机确认。

## Testing

待执行：折叠态在把手和内容区两处上滑都能连续跟手展开、按住在屏幕上不回退、松手未达阈值回弹、展开态列表到顶下滑直关、回复加载前后高度有过渡；**第四轮重点**：弹入动画 240ms 内上滑抬手不重播弹出、跟手前 40dp 无逐帧顿挫（布局尺寸与 backdrop 采样源不变）、到顶当帧即交还滚动权且手指不离屏可立即滚内容（含 fling 惯性）、把手在展开补间中途介入后行程不丢、展开到顶时面板底部导航区回到屏内、三种材质下合成层平移的折射位置正确；**第五轮重点**：回复很少时展开到顶、在列表下方空白区下滑可跟手下移并在 40dp 后关闭，"已显示全部回复"提示仍在最后一条回复之后、不跳到底部、展开瞬间无感知跳动；回复多时行为不变；`SheetGestureUiTest` 与 `NestedReplyUiTest` 回归。**第六轮重点**：连续上滑首次到顶后列表立即滚动、面板到顶后无自行补完位移、与「到顶→下滑→归位→继续上滑」两条路径体感一致、抬手展开（≥40dp）的 spring 补间与未达阈值回弹不受影响。**第七轮重点**：首次到顶与归位到顶两条路径的交接帧行为一致、面板到顶后不再有任何后台位移、展开态下滑关闭仍按 40dp 判定。`SheetGestureUiTest` 已新增 `expandableSheetHandsOffListScrollWithinSameGesture`，一次连续手势内上滑到顶后继续上滑，断言列表滚动偏移增长且面板停止位移；`expandableSheetStopsMovingAtTopWhileListKeepsScrolling` 用两段手势断言到顶后面板 top 恒定、列表偏移继续增长，覆盖第 12 条的 layout-phase 同帧交接。**第八轮重点**：真机慢拖录屏对比「首次上滑到顶」与「下滑归位后再上滑」两条路径的列表首帧位移是否与面板到顶同帧、跟手前 40dp 无逐帧顿挫、三种材质下 `.offset` 位移的折射采样源正确。

**第十轮重点**：折叠态与展开态下滑松手关闭、遮罩点击关闭、返回键关闭都逐帧连贯，三材质均确认；折叠态退出行程缩为面板自身高度；退出总时长仍为 240ms（不早于 180ms 消失）；进入动画观感不变；展开态退出期间面板尺寸不变、位置单调下移不回跳；`SheetGestureUiTest` 新增 `collapsedSheetDismissTravelStaysWithinPanelHeight`（手动时钟推进 120ms，断言面板下移且位移小于面板高度，旧实现按 `maxHeight` 取样会失败）、`sheetStaysVisibleUntilExitSlideCompletes`（200ms 仍在、300ms 已移除，保证 `exitProgress` 注册在 Transition 内维持 240ms）、`expandedSheetDismissKeepsPanelHeightAndMovesDownward`（展开态退出高度不变、位置单调下移）。若真机仍跳步，再评估去重复 `.clip` 与显式 `shadow = null`（Step 3）及遮罩自淡出（Batch 2）。

**作者 review 后**：`SheetGestureUiTest` 的 `expandableSheetPinsGeometryWhileIdleBeforeFirstGesture` 换成 `expandableSheetDefersGeometryPinningUntilFirstGesture`（起手前 `LocalSheetExpandGrowth` 必须为 0、首次手势后 >0 且折叠视觉位置不跳）；新增 `expandableSheetCollapsedHeightFollowsRepliesLoadedAfterEnter`（入场后再加 10 条回复，折叠 top 必须上移）、`expandableSheetHandleRetractsTravelBeforeDraggingDown`（把手上拖 30dp 再下拖 12dp 松手，面板必须回到折叠 top）、`expandableSheetConsumesUpdatedTopInsetBeforeHandingOffToTheList`（先以 `Dp.Unspecified` 组合、再更新成 64dp，逐步 10dp 慢拖到顶，断言到顶后两步内列表已开始滚动且面板停在顶栏下方）。真机重点：展开途中往回拖不再卡在半开、晚到的回复能把折叠高度撑起来、到顶交接不再多滑一个顶栏高度、展开态下滑直关与 40dp 阈值不受影响。用例注意两点：`performTouchInput` 的偏移是**像素**，按 `LocalDensity` 换算成 dp 才能跨密度稳定；同一手势可以跨多次 `performTouchInput` 调用延续（指针状态按 root 缓存、随 dispatcher 重建恢复），因此能逐步下推并在每步后读面板位置与列表偏移。

**第十一轮影响**：根节点进出都不再有整屏 alpha 层，面板进出只做布局位移不淡出；遮罩透明度改在绘制期计算（拖动因子不变、进场乘 180ms `enterAlpha`、退场乘 `1 - exitProgress`），拖动/回弹/进出期间不再重组 sheet 作用域；`modal-scrim` 在 `targetState=false` 后不可点，退出期重复点击不会二次 `dismiss`。进入位移并入 `.offset{}` 后与拖动/展开/退出同构，展开面板仍按屏幕高度取样，非展开面板按进场首帧冻结高度取样，进入期间（含内容晚到）面板高度与行程都不跳。Step 3 后 `drawBackdrop` 不再挂 `ShadowElement`，backdrop 路径不再套外层 `clip`（靠库内 Offscreen+shape 裁切）；`backdrop == null` 的降级路径仍 `clip(panelShape).background(containerColor)`。退出仍是 240ms tween、初速度 0，Batch B 的带速弹簧未做。退出中途被重新打开时 `enterLift` 立即接替、`exitLift` 归零，可能出现一次小幅位置跳变（`enterFraction` 从当前值继续，非零起点），属未处理边缘场景。

**第十一轮重点**：真机对照浅/深色 × 三种材质 + 半透明降级，折叠/展开 × 松手/遮罩/返回键关闭：面板只滑出不淡出是否接受、遮罩淡出是否与面板同步、圆角/边框/高光与改前截图是否有差异（删 clip 仅此处有差异风险，有差即只回退删 clip 一行）；进场应为面板从下滑入、遮罩淡入、内容高度稳定；`dumpsys gfxinfo <包名> framestats` 记录退出段修复前后对照。用例：`enteringSheetSlidesUpInLayoutChannelWithFrozenTravel`、`scrimTapDuringExitDoesNotDismissAgain` 及既有退出三条回归。

**第十二轮（收尾统一）**：按用户要求把遮罩进场淡入从 `tween(180)` 统一为 `tween(240)`，与面板进入位移、退出位移和遮罩退出淡出保持同一时长；`enterAlpha` 仍只在遮罩 `drawBehind` 内读取，遮罩在 240ms 内与面板同帧淡入/滑入。其余行为、三材质与手势不变，`SheetGestureUiTest` 的 `enteringSheetSlidesUpInLayoutChannelWithFrozenTravel`（48ms/148ms 采样断言早期位置严格上移）在 240ms 下仍成立。

**第十三轮（退出期触摸穿透）**：真机对照 FlClash（`ModalBarrier`/`_ModalScope` 在 reverse 动画期间用 `IgnorePointer` 包裹）发现，本应用关闭动画 240ms 内下层列表完全不能滑，必须等 `AnimatedVisibility` 移除内容。根因是遮罩 `Box` 即使 `clickable(enabled = false)` 仍挂着 `detectTapAndPress`，`awaitFirstDown().also { it.consume() }` 会吞掉 down 事件（Compose foundation 1.10.5 无 `enableUserInteraction`/IgnorePointer 子树 API，已核对源码，先前「disabled 可能穿透」的判断不成立）。方案①：遮罩改为 `.then(if (dismissEnabled && visibility.targetState) Modifier.clickable(...) else Modifier)`，退出期整个点击节点撤掉而非禁用，hit test 直接落到下层 `topic-posts`/底层可点击内容；同时 `visibility.targetState` 翻转时遮罩参与一次重组，成本仅遮罩自身。注意只对「面板上方空白区」立即可滑：展开态面板本体仍由自身的 `nestedScroll`/`pointerInput`/LazyColumn 拦截触摸，属于面板内部而非遮罩问题。`SheetGestureUiTest` 新增 `scrimPassesTouchThroughToUnderlyingContentDuringExit`（可见期点遮罩只 dismiss 不穿透；退出期同一点击命中下层可点击内容）。未改返回键、`BackHandler(visibility.targetState)` 门控、面板本体命中与手势状态机。

**第十四轮（Batch B · 退出改用带松手初速度的临界阻尼弹簧）**：把退出进度从固定 `tween(240)`（初速度 0）换成 FlClash `SnapSheetRoute` 同参数弹簧。参数：`dampingRatio = 1f`、`stiffness = 1000f / 3f`（ω = √(1000/3) ≈ 18.26）、`visibilityThreshold = 0.001f`；零速收尾约 506ms（解析计算），初速度越快越短（截断在 ω 时约 378ms）。驱动方式：`Transition.animateFloat` 不支持注入 `initialVelocity`（且 `transitionSpec` 是 @Composable、在 segment 变化时重算），改为在 `AnimatedVisibility` 内容作用域内 `remember { Animatable(0f) }` + `LaunchedEffect(visibility.targetState)`：进入时 `snapTo(0f)`，退出时 `animateTo(1f, spring(...), initialVelocity = releaseVelocity)`；`exitProgress.value` 仍只在 `.offset{}` 与遮罩 `drawBehind` 内读取，动画期不重组。`AnimatedVisibility` 内容移除改由一条占位 `transition.animateFloat` 撑住：进入方向 `tween(0)`，退出方向用同参数零速弹簧（零速是收尾时长上界，真实弹簧带正初速度只会更早结束；Value 不被读取）——这样内容不会早于弹簧收尾被移除，也不会像固定 520/580ms 占位那样让快甩后不可见内容多挂一百多毫秒。初速度来源：`settle(velocity)` 与 `settleExpandedDismiss(velocityPx)` 在决定 dismiss 前把向下速度（px/s）按当前剩余 `travel = panelHeight - offset - lift` 归一化为进度/秒并 `coerceAtMost(ω)`（与 FlClash `_launch` 的 `min(strength, 1) * omega * distance` 等价），存入 `releaseVelocity`；遮罩点击、`BackHandler` 与外部程序化关闭显式/默认保持 0；完全隐藏与重新打开时清零。展开到顶的下滑与把手拖拽都把 `onPreFling(available.y)` / `onDragStopped(velocity)` 的速度传入 `settleExpandedDismiss`。中途重开时 `LaunchedEffect(true)` 取消弹簧并 `snapTo(0f)`，`exitLift` 由 `!visibility.targetState` 门控立即归零，内容不销毁。全局影响：所有 `CommunitySheet`（回复面板、action sheet、设置/资料等底部弹窗）的遮罩/返回键/程序化关闭都从 240ms tween 变为约 506ms 弹簧，手势松手关闭按松手速度加快；这是按方案接受的观感变化。`SheetGestureUiTest`：既有 120/200/300ms 断言按新时长重算（`sheetStaysVisibleUntilExitSlideCompletes` 改为 200/420ms 仍在、640ms 已移除，其余退出用例最终推进改 700ms）；新增 `fastFlingDismissOutpacesSlowRelease`（同样位移下快甩 64ms 的位移明显大于停顿 400ms 后零速松手）与 `reopenDuringExitRestoresSheetWithoutReset`（退出 120ms 时重开，内容未 dispose、面板回到原位、之后仍可正常关闭）。未做：真机录屏/`gfxinfo` 验收与仪器测试实跑（本机无 Android SDK，CI 仅 `assembleDebug`）。
