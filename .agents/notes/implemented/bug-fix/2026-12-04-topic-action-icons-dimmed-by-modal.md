# Agent Note: 弹窗期间按钮与开关不再被额外压暗

Status: implemented

## Problem

真机发现：打开「查看更多回复」弹窗时，页面被 scrim 正常压暗，但帖子详情右下角操作栏的图标还会**额外**再暗一档；关闭弹窗后 scrim 渐隐，图标亮度却阶跃式跳回。点同一操作栏里的「写回复」弹窗没有该现象。

根因不在 scrim，也不是[回复面板展开连续性](./2026-12-03-reply-sheet-expand-continuity.md)那轮重构的回归：`TopicScreen` 把「有弹窗」直接算成 `enabled = !showing` 传给帖子与底栏，`IconButton(enabled = false)` 会把 `LocalContentColor` 降为 disabled 内容色（alpha ≈ 0.38），显式写 `.75f * LocalContentColor.current.alpha` 的 tint 与 `if (enabled) 1f else .38f` 的颜色随之从 0.75 掉到约 0.285。scrim 是 `fadeOut(180)` 连续淡出，而 `enabled` 是布尔翻转，两者不同步即表现为跳变。「写回复」的 `ReplyEditorSheet` 在 `TopicScreen` 之外，不参与 `showing` 计算，所以正常。

后续真机确认同一根因还波及三处，故扩展修复范围：帖子顶栏的返回 / 关注 / 更多三个按钮（`TopBarIconButton` 的 `tint.copy(alpha = if (enabled) 1f else .38f)` 与玻璃态 `LiquidButton` 的 `LocalContentColor.copy(alpha = 0.38f)`）；帖子底栏的「写回复」「楼层索引」按钮（上一轮只改了显式 `Icon` tint，按钮内文字与图标仍吃 `LiquidButton` 的 disabled 内容色）；以及「我的 → 设置」里点开字体大小等选项弹窗时的 4 个 `CommunitySwitch`（`opacity = if (enabled) 1f else .4f`，其 `enabled` 同样是 `!showing`）。

## Decision

拆分「交互禁用」与「视觉禁用」：`enabled` 保持 `!showing` / `bottomEnabled`，继续负责阻止点击穿透；新增 `visuallyEnabled` 只表示业务上不可用，由 `TopicScreen` 以 `!state.loading && !state.jumping` 一次算出，沿 `TopicPost`、`TopicBottomBar`、`TopicReactionButton` 三个签名以带默认值的尾部参数下传（默认 `= enabled`，其余调用点语义不变）。

图标 tint 与回应按钮 `inactiveColor` 统一改为 `.75f * if (visuallyEnabled) 1f else .38f`，不再读 `LocalContentColor.current.alpha`。`TopicPost` 与 `TopicBottomBar` 各算一个 `iconAlpha(businessEnabled)` 供本文件内所有图标复用。同一根因下 `MoreHoriz`（原本未显式 tint、直接吃 `IconButton` 的 disabled 内容色）一并补上显式 tint，否则右下角仍会有一枚图标继续变暗。

作者 review 补充：第一版 `iconAlpha` 只看全局 `visuallyEnabled`，把每个按钮各自的业务态漏掉了——单帖请求 `state.busy`、无 Boost 权限、话题关闭时的楼层回复仍显示得可用。改为 `iconAlpha(businessEnabled) = .75f * if (visuallyEnabled && businessEnabled) 1f else .38f`，每个图标按自身条件传值：Boost 传 `canBoost`，编辑传 `editableBy`，回复传 `!detail.closed`，更多传 `!busy`，解决方案传 `canAccept || canUnaccept`，回应按钮传 `canReact && !busy`。`TopicReactionButton` 的 `visuallyEnabled` 也按同样口径由调用方算好再传入。交互仍由各 `IconButton` 的 `enabled` 决定，视觉与交互分层不变。

因此弹窗打开期间图标亮度恒定，只剩 scrim 的连续压暗；加载中与跳楼时仍保留 `.38f` 的业务禁用提示。`CommunitySheet`、`LiquidModal`、任何手势逻辑都不改。

扩展部分把同一拆分下沉到四个通用组件：`LiquidButton`、`TopBarIconButton`、`TopBarTextButton`、`CommunitySwitch` 各增加一个**带默认值的尾部参数** `visuallyEnabled: Boolean = enabled`，内容色 / tint / 背景 / 文字 / 开关 opacity 只跟随它；`clickable(enabled)`、`toggleable(enabled)`、`IconButton(enabled)`、`isInteractive` 以及语义与焦点屏蔽仍由 `enabled` 控制。默认值 `= enabled` 保证其它所有调用点的既有「业务不可用就变淡」语义零变化。

三处接线：`TopicTopBar` 不改签名（androidTest 有 3 个位置参数调用点，且 `more` 是 trailing lambda），直接由已持有的 `state` 推导 `visuallyEnabled = !state.loading && !state.jumping` 传给关注 / 更多；关注按钮额外保留 `followBusy` / `authorLoading` 的业务变淡，更多按钮保留 `detail == null` 的变淡。**返回键单独传 `visuallyEnabled = true`**：它在加载 / 跳楼时依然可点，按自身条件就不该变淡，弹窗期仍由 `enabled` 冻结点击并交给 scrim 压暗。`TopicBottomBar` 复用上一轮的 `visuallyEnabled` 参数，把 `!floorEditing && !detail.closed` 与 `!floorEditing && !state.loading` 组合后传给两个 `LiquidButton`。`SettingsScreen` 的 4 个开关没有业务禁用态，传 `visuallyEnabled = true`，只保留 `enabled = !showing` 的点击冻结。

楼中楼补同一分层：`ThreadPreviewPost` 增加带默认值的尾参 `visuallyEnabled = enabled`。`TopicScreen` 最初另算 `threadVisualEnabled = threadVisibility.targetState && !covered && !state.loading && !state.jumping`，与 `threadEnabled` 的差别只在于**不含 `!overlayShowing`**；上游合入前修复把这一局部口径收敛为页面统一的 `visualEnabled = !state.loading && !state.jumping`，楼中楼图标不再单独按"退场中 / 被遮挡"变淡，弹窗期间的点击冻结仍由 `threadEnabled` 的 `!overlayShowing` 负责。这样长按回复打开「回应」浮层时点赞 / 回复图标只被 scrim 连续压暗，关闭时无阶跃，且与页面其它按钮共用一套亮度口径。

上游合入前修复（本地同步）：`TopicBottomBar` 原先用单一 `available`（含 `enabled`）同时管三个主帖按钮，拆出 `visuallyEnabled` 后只有点赞接了 `busy` / `canReact`，Boost 与编辑的 tint 只看权限，主帖请求进行中（`state.busy` 含主帖 id）、加载中、楼层编辑中仍显示全亮。改为先算 `originalAvailable = !floorEditing && !loading && 有主帖 && 主帖不在 busy`，再派生 `canReact` / `canEdit` / `canBoost`；点赞、编辑、Boost 的 `enabled`、`visuallyEnabled` 与 `iconAlpha` 统一使用对应的 `canXxx`，弹窗冻结的 `enabled` 仍独立保留。`ThreadPreviewPost` 的编辑图标补显式 tint（`visuallyEnabled && canEdit` 决定 `.75f` / `.38f`），楼中楼编辑请求中同样变淡。注意此处的 `canXxx` 是**主帖三个按钮各自**的业务态，与 `ThreadPreviewPost` 内保留的本地 13-3 `replyVisual` / `canReply`（不含 overlay、按关闭/归档态判断）是两套口径，同步上游补丁时不能整文件覆盖。同步时还修正了本地测试文件三处长期存在的错误 import：`CommunityDirectoryState` / `FeedState` / `TopicState` 原写在 `com.kudo.android.data`，实际定义在 `ui.account` / `ui.feed` / `ui.topic`（与上游 `a3ad4a02`、`be463227` 的 import 修正一致）。androidTest 不进常规 CI，这类错误此前未被编译暴露。

网络管理页扩展把同一拆分下沉到非玻璃态表单组件：`CommunityIconButton` / `CommunityButton` 各增加带默认值的尾部参数 `visuallyEnabled: Boolean = enabled`，图标 tint / 背景 / 文字色只跟随它，`clickable(enabled)` 仍负责点击冻结；工具栏分支把已有的 `visuallyEnabled` 一并透传给 `TopBarIconButton` / `TopBarTextButton`（此前漏传）。`EdgeSelectionCard` / `RequestLimitsCard` 各增加一个同名尾部参数向下透传：无业务态的开关直接传 `visuallyEnabled`，有业务态的「重新优选」「恢复默认」按钮传 `visuallyEnabled && 业务条件`，保留 `selecting` / `busy` / 非均衡模式下的变淡提示。`DohSettingsScreen` 的 6 处入口（DoH 总开关、VPN 自动切换、优选卡片、添加服务器、服务器 More、限流卡片）统一传 `visuallyEnabled = true`，只保留 `enabled = !showing` 的点击冻结；弹窗内的 `DohAction` 用的是业务态 `checking`，不动。

## Existing note audit

按 `expandable` / `图标` / `disabled` / `亮度` 检索 `.agents/notes/`：[回复面板展开连续性](./2026-12-03-reply-sheet-expand-continuity.md)记录的是面板高度与手势契约，本篇不动其决定，只说明该 bug 不是它的回归；[可展开底部面板](../feature/2026-10-10-coolapk-sheets.md)与[楼中楼回复面板](../feature/2026-10-10-nested-replies.md)只涉及面板接线，无重叠。无过时或可吸收的提案，无需归档。扩展阶段再按 `visuallyEnabled` / `LiquidButton` / `CommunitySwitch` / `TopBarIconButton` 复检，仍无其它同主题实现笔记；本次是同一决策的覆盖面扩展，故就地更新本篇而不另起新篇，避免一个契约拆成两处记录。

## Alternatives considered

- **A（最小）：把 7 处 tint 直接固定为 `.75f`** — 改动最小、零风险，但加载中 / 跳楼中等业务禁用态也一并失去变淡提示；本次选择保留视觉禁用语义，故不采用。
- **B：给 alpha 加 `animateFloatAsState`** — 能把阶跃抹成渐变，但弹窗期间图标仍比周围多暗一档，且新增动画状态与 scrim 时长耦合，治标不治本。
- **C：调 scrim 淡出时长去对齐状态翻转** — 同样没解决额外变暗，还把动效时长绑死在 `AnimatedVisibility` 语义上，且退出动画与 `currentState` 翻转本就错开。
- **用 `CompositionLocal` 下发视觉禁用态** — 免于改三个函数签名，但隐式依赖比显式参数更难追踪，且测试调用点会静默吃到宿主默认值，放弃。
- **扩展时给 `TopicTopBar` 加参数** — 会让 `PostDeviceUiTest` 等 3 个位置参数调用点把 `more` 的 lambda 错位绑定到新参数，且 `TopicScreen` 的 trailing lambda 也无法再对应最后一个参数；它本来就持有 `state`，内部直接推导更省、零调用点改动。
- **把新参数默认值写成 `true`** — 会让应用广场、分类页、登录 / 验证、DoH 设置、搜索筛选等所有既有调用点的「业务禁用变淡」提示一并消失，回归面远大于本次问题；默认 `= enabled` 才能保证零回归。
- **只在设置页把 `CommunitySwitch` 的 `enabled` 改成 `true`** — 能不变暗，但弹窗期间的开关就可点了，破坏模态总开关的防穿透语义（楼层编辑等无 scrim 场景也依赖它），放弃。

## Consequences

- **收益**：弹窗期间图标只被 scrim 压暗、关闭时亮度连续恢复；写回复 / 回应 / Boost / 解决方案 / 目录等弹窗表现一致；加载与跳楼态的禁用提示仍在。
- **代价与已知上限**：`visuallyEnabled` 负责弹窗冻结的总开关，但每个图标的亮度还要与自身业务态相与；`TopicPost` / `TopicBottomBar` / `ThreadPreviewPost` 的调用方必须把 `busy` / `canBoost` / `closed` 等条件传对，漏传就会重新出现「看似可用」的图标。`visuallyEnabled` 仍只看全局 `loading` / `jumping`；不能退回读 `LocalContentColor.current.alpha`。主帖三按钮已收敛为组件内部派生 `canXxx`，调用方只需传 `visuallyEnabled`；楼中楼编辑/回应/回复仍各自判断业务态，两处口径需同步维护。
- 三个新增参数都是带默认值的尾部参数，androidTest 里的位置参数调用无需改动。
- **扩展收益**：顶栏三按钮、底栏「写回复」「楼层索引」的文字与图标、设置页 4 个开关在弹窗期间亮度恒定，关闭时不再阶跃；所有未接线的调用点因默认值 `= enabled` 保持原样。
- **扩展已知上限**：`CommunityCheckbox` / `CommunityTextField` / `CommunityRadio` 等非玻璃态表单组件仍按 `enabled` 变淡，本次未纳入（这些页面的 `enabled` 多为业务态而非模态态）；若日后发现某处也把弹窗态并入 `enabled`，需按同一方式单独接线。`TopicTopBar` 与 `TopicScreen` 各自从 `state.loading / jumping` 推导 `visuallyEnabled`，两处需同步维护。
- **网络管理页扩展收益**：DoH 总开关、VPN 自动切换、本地优选卡片、添加服务器、服务器 More、恢复默认按钮在弹窗期间只被 scrim 压暗，关闭时无亮度阶跃，点击仍冻结；优选中 / 忙碌中 / 非均衡模式的业务变淡仍在。
- **网络管理页扩展已知上限**：`EdgeSelectionCard` / `RequestLimitsCard` 的 `visuallyEnabled` 与 `enabled` 需同步下传，日后新增内部按钮 / 开关时若只接 `enabled` 会重新引入压暗；弹窗内 `DohAction` 仍按业务态 `checking` 变淡，属预期。
- 四个扩展参数同样都是带默认值的尾部参数（`LiquidButton` 放在 `content` lambda 之前），androidTest 里的位置参数与 trailing lambda 调用无需改动。网络管理页扩展新增的 4 个尾部参数（`CommunityIconButton` / `CommunityButton` / `EdgeSelectionCard` / `RequestLimitsCard`）同样带默认值，其它调用点零改动。

## Verification

`git diff --check` 与 `npm run verify-notes` 通过。本机只有 JDK 8、无 Android SDK，未执行 Gradle 编译、androidTest 与真机回归；编译由 CI 确认。合入前修复同步新增复现用例 `bottomBoostIconDimsWhileOriginalPostRequestIsRunning`，比较主帖 busy 前后底栏 Boost 图标亮度，对应上游同名用例（上游文件 `PrReviewTopicIconsRegressionUiTest.kt`，本地并入 `PrReviewRegressionUiTest.kt`）。自动化回归位于 `app/src/androidTest/java/com/kudo/android/PrReviewRegressionUiTest.kt`：`boostIconFollowsItsOwnBusinessState` 覆盖无权限 Boost 变淡、`bottomBoostIconDimsWhileOriginalPostRequestIsRunning` 覆盖主帖 busy 变淡、`backIconKeepsBrightnessWhileLoading` 覆盖加载中返回键亮度不变、`threadIconsFollowBusinessStateNotOverlayFreeze` 覆盖楼中楼冻结交互而不变暗；androidTest 不进 CI，需显式构建安装后运行。手感按真机验收：打开「查看更多回复」时操作栏图标、顶栏返回 / 关注 / 更多、底栏「写回复」「楼层索引」均不比周围多暗一档；设置页点开字体大小等选项弹窗时 4 个开关不额外变淡；关闭各类弹窗均无亮度阶跃；上述按钮在弹窗期间仍不可点；加载 / 跳楼 / 帖子关闭 / 关注请求中 / 无 Boost 权限 / 单帖发送中的业务变淡仍在；加载时返回键保持正常亮度且可点；楼中楼长按开「回应」时点赞与回复只随遮罩过渡、遮罩后点击不生效。写回复弹窗、前几轮展开跟手与空白区下滑行为、以及其它页面按钮的禁用外观均不变。网络管理页验收：打开服务器管理 / 编辑 / 恢复默认弹窗时，总开关、VPN 自动切换、本地优选卡片、添加服务器、服务器 More、恢复默认按钮不额外变暗且关闭无阶跃，弹窗期间仍不可点；优选中 / 忙碌中 / 非均衡模式的业务变淡提示仍在。
