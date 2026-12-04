# Agent Note: 图片关闭归位等待系统栏布局稳定

Status: implemented

## Problem

真机发现：查看图片点击返回时，归位动画先把图片送到原缩略图位置**上方一点**，动画结束、查看器移除后缩略图再跳回原位。跳变量与系统导航栏高度量级一致。

`MainActivity` 启用 `enableEdgeToEdge()`，查看器打开时 `GalleryWindow.hide()` 隐藏 `systemBars`、关闭时 `restore()` 恢复，`WindowInsets.navigationBars` 的 bottom 因此经历 `0 → H` 的异步变化。原 `restoreAndAwaitLayout()` 只判 `isVisible(statusBars/navigationBars)` 并等一帧——等的是系统栏可见标志，不是 Compose 侧 insets 已分发、底层列表与 `bringIntoView` 滚动已稳定。而 `ImageScreen` 的 `destination = anchor.snapshot()?.imageFrame(origin, transform.ratio)` 是一次性常量帧，`GalleryTransition.kt` 只把 `from → to` 做 lerp 绘制，终点不跟随后续布局。于是终点取到 inset 恢复过程中的中间态，`clear()` 后缩略图落到稳定位置，形成向下跳变。

同一份代码里 `TopicScreen` 的 `quickScrollTarget`、`TopicControls` 的底栏 `navigationBarsPadding()`、`ImageScreen` 的查看器底部信息都读了导航栏 inset，唯独归位 / reveal 链路没有：`RichContent` 的 `bringIntoView` 使用 `TopicPost` 传入的硬编码 `galleryBottomInset = 110.dp`，只代表帖子底栏，不含 H。

## Decision

采用方案 C（诊断优先）：只收紧关闭前的等待条件，不动转场绘制、不动坐标换算、不动 `bringIntoView` 的 110dp 参数、不动任何手势。

`GalleryWindow` 在构造时保存隐藏前的 `statusBars.top` 与 `navigationBars.bottom`。`restoreAndAwaitLayout(origin: () -> Offset)` 在原有 `isVisible` 判定之外，增加三项条件后连续两帧成立才返回：insets 回到隐藏前的初始值、insets 数值本身不再变化、查看器窗口原点 `origin` 不再变化；返回前再等一帧让 Compose 完成重组与布局。`origin` 由 `ImageScreen` 的调用点以 `{ origin }` 传入，lambda 读取的是 Compose state 的实时值。

`withTimeoutOrNull(400)` 与「超时也继续」的降级语义保持不变：放宽超时会扩大关闭延迟并改变既有 UI 测试的时序，而真机上系统栏恢复通常远小于 400ms。

明确不做：不给 `imageFrame()` 的 `bounds` 加减 H。edge-to-edge 下 `positionInWindow()` 的窗口原点稳定，缩略图与查看器处于同一坐标系，硬加偏移会引入与机型（三键 / 手势 / 横屏）相关的固定误差。

## Existing note audit

按 `归位` / `bringIntoView` / `imageFrame` / `insets` 检索 `.agents/notes/`：[编辑工具栏滚动引导与图片加载反馈](./2026-10-15-editor-toolbar-and-gallery-progress.md)只涉及查看器长图加载进度与工具栏提示；[图片导出菜单](../feature/2026-10-10-image-export-menu.md)记录图片操作入口；[二级页面转场](../feature/2026-11-30-predictive-back-horizontal-transition.md)记录的是 NavHost 水平覆盖；[回复面板展开连续性](./2026-12-03-reply-sheet-expand-continuity.md)属于底部面板手势，均不与本篇的关闭归位坐标链重叠。无过时或可吸收的提案，无需归档。

## Alternatives considered

- **A：把 `galleryBottomInset` 改为 `110.dp + WindowInsets.navigationBars` 实时高度** — 能让 `bringIntoView` 请求区在导航栏恢复后仍正确，但跨 `TopicPost` / `RichContent` 两处，需先由真机确认方案 C 是否足够；本批不做。
- **B：动画期间每帧重取 `anchor.snapshot()` 刷新 `flight.to`** — 不管 inset 与滚动怎么稳定都成立，是终极兜底；但要处理 anchor 已 detach 的兜底并改动 `GalleryTransitionLayer` 的帧输入，代价最大，本批不做。
- **在 `imageFrame()` 里给 `bounds` / `visibleBounds` 减去导航栏高度** — 误把「布局尚未稳定的中间态」当成「坐标系缺一个常量」，会引入固定偏移且无法适配不同导航模式，放弃。
- **放宽 400ms / 1200ms 超时** — prepare 与 reveal 的超时彼此独立，新增的稳定判定正常只需数帧；放宽只会扩大最坏情况下的关闭延迟并改变测试时序，放弃。

## Consequences

- **收益**：归位终点在系统栏 insets 与窗口原点稳定之后取值，不再采到 `0 → H` 过渡的中间态；`imageFrame()`、`GalleryTransitionLayer`、`GalleryImagePage`、图片手势与 `SheetGesture` 相关逻辑零改动。
- **代价与已知上限**：View 侧 insets 稳定不等于 Compose 布局必然完成，只是多等两帧；`bringIntoView` 的 110dp 仍未计入 H，若真机仍有残留跳变，需补方案 A 或 B；系统栏动画异常缓慢时仍可能 400ms 超时降级。`ImageGalleryUiTest` 在 Compose 测试环境里不产生真实的 `0 → H` 过渡，该 bug 无自动化覆盖。

## Verification

`git diff --check` 通过。本机只有 JDK 8、无 Android SDK，未执行 Gradle 编译与真机回归；编译由 CI 确认。真机验收：关闭图片时量跳变像素是否接近 `WindowInsets.navigationBars.getBottom(density)`，关掉系统动效（`galleryMotionEnabled=false` 时 `progress.snapTo(1f)`）复现可排除动画时序因素；同时确认打开转场、双指缩放、翻页、快速连点与返回键关闭均不受影响。
