# Agent Note: 弹窗期间帖子操作栏图标不再被额外压暗

Status: implemented

## Problem

真机发现：打开「查看更多回复」弹窗时，页面被 scrim 正常压暗，但帖子详情右下角操作栏的图标还会**额外**再暗一档；关闭弹窗后 scrim 渐隐，图标亮度却阶跃式跳回。点同一操作栏里的「写回复」弹窗没有该现象。

根因不在 scrim，也不是[回复面板展开连续性](./2026-12-03-reply-sheet-expand-continuity.md)那轮重构的回归：`TopicScreen` 把「有弹窗」直接算成 `enabled = !showing` 传给帖子与底栏，`IconButton(enabled = false)` 会把 `LocalContentColor` 降为 disabled 内容色（alpha ≈ 0.38），显式写 `.75f * LocalContentColor.current.alpha` 的 tint 与 `if (enabled) 1f else .38f` 的颜色随之从 0.75 掉到约 0.285。scrim 是 `fadeOut(160)` 连续淡出，而 `enabled` 是布尔翻转，两者不同步即表现为跳变。「写回复」的 `ReplyEditorSheet` 在 `TopicScreen` 之外，不参与 `showing` 计算，所以正常。

## Decision

拆分「交互禁用」与「视觉禁用」：`enabled` 保持 `!showing` / `bottomEnabled`，继续负责阻止点击穿透；新增 `visuallyEnabled` 只表示业务上不可用，由 `TopicScreen` 以 `!state.loading && !state.jumping` 一次算出，沿 `TopicPost`、`TopicBottomBar`、`TopicReactionButton` 三个签名以带默认值的尾部参数下传（默认 `= enabled`，其余调用点语义不变）。

图标 tint 与回应按钮 `inactiveColor` 统一改为 `.75f * if (visuallyEnabled) 1f else .38f`，不再读 `LocalContentColor.current.alpha`。`TopicPost` 与 `TopicBottomBar` 各算一个 `iconAlpha` 供本文件内所有图标复用。同一根因下 `MoreHoriz`（原本未显式 tint、直接吃 `IconButton` 的 disabled 内容色）一并补上显式 tint，否则右下角仍会有一枚图标继续变暗。

因此弹窗打开期间图标亮度恒定，只剩 scrim 的连续压暗；加载中与跳楼时仍保留 `.38f` 的业务禁用提示。`CommunitySheet`、`LiquidModal`、任何手势逻辑都不改。

## Existing note audit

按 `expandable` / `图标` / `disabled` / `亮度` 检索 `.agents/notes/`：[回复面板展开连续性](./2026-12-03-reply-sheet-expand-continuity.md)记录的是面板高度与手势契约，本篇不动其决定，只说明该 bug 不是它的回归；[可展开底部面板](../feature/2026-10-10-coolapk-sheets.md)与[楼中楼回复面板](../feature/2026-10-10-nested-replies.md)只涉及面板接线，无重叠。无过时或可吸收的提案，无需归档。

## Alternatives considered

- **A（最小）：把 7 处 tint 直接固定为 `.75f`** — 改动最小、零风险，但加载中 / 跳楼中等业务禁用态也一并失去变淡提示；本次选择保留视觉禁用语义，故不采用。
- **B：给 alpha 加 `animateFloatAsState`** — 能把阶跃抹成渐变，但弹窗期间图标仍比周围多暗一档，且新增动画状态与 scrim 时长耦合，治标不治本。
- **C：调 scrim 淡出时长去对齐状态翻转** — 同样没解决额外变暗，还把动效时长绑死在 `AnimatedVisibility` 语义上，且退出动画与 `currentState` 翻转本就错开。
- **用 `CompositionLocal` 下发视觉禁用态** — 免于改三个函数签名，但隐式依赖比显式参数更难追踪，且测试调用点会静默吃到宿主默认值，放弃。

## Consequences

- **收益**：弹窗期间图标只被 scrim 压暗、关闭时亮度连续恢复；写回复 / 回应 / Boost / 解决方案 / 目录等弹窗表现一致；加载与跳楼态的禁用提示仍在。
- **代价与已知上限**：`visuallyEnabled` 只看全局 `loading` / `jumping`，不含单帖 `state.busy`（发送中）与 `detail.closed`；这些态仍由 `enabled` 保证不可点，但不再单独改变图标亮度。若以后要恢复逐帖变淡，需把业务态按 post 细化，不能重新读 `LocalContentColor.current.alpha`。
- 三个新增参数都是带默认值的尾部参数，androidTest 里的位置参数调用无需改动。

## Verification

`git diff --check` 通过。本机只有 JDK 8、无 Android SDK，未执行 Gradle 编译与真机回归；编译由 CI 确认，手感按真机验收：打开「查看更多回复」时操作栏图标不比周围多暗一档、关闭无阶跃、写回复弹窗表现一致、加载与跳楼时仍变淡、前几轮展开跟手与空白区下滑行为不变。
