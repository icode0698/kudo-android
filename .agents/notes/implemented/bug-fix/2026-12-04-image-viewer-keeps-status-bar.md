# Agent Note: 图片查看器不再隐藏状态栏，消除关闭归位跳变

Status: implemented

## Problem

真机：帖子详情点开图片再返回，图片先回到原位置**上方一点**，然后阶跃跳回原位；用户实测「无系统导航栏时正常」，并明确该词指的是屏幕**顶部状态栏**（`statusBars`），不是底部 `navigationBars`。

因果链：`MainActivity.kt:22` 是 `enableEdgeToEdge()`，内容绘制到系统栏之后；`ImageScreen.kt` 的 `GalleryWindow.hide()` 用 `controller.hide(WindowInsetsCompat.Type.systemBars())` 同时隐藏状态栏与底部导航栏，于是 `TopicControls.kt:70` 顶栏 `statusBarsPadding()` 变为 0 → `TopBarMaterial.kt:83-94` 实测 `headerHeight` 变小 → `TopicScreen.kt:263` 的 `LazyColumn(contentPadding = PaddingValues(top = padding.calculateTopPadding()))` 变小，帖子内容整体靠上。关闭时 `restore()` 恢复状态栏，但 `restoreAndAwaitLayout()` 只判 `isVisible` 加等一帧，Compose inset 分发 / padding 重测 / 列表重排尚未稳定；`ImageScreen.kt:111` 的 `destination = anchor.snapshot()?.imageFrame(origin, transform.ratio)` 是**一次性常量帧**，取在这个中间态偏上；`GalleryFlight` 跑完 240ms 后 `ImageGallery.kt:175` 的 `finally { clear() }` 移除查看器，`RichContent.kt:899` 的缩略图按稳定后的真实位置显形，二者不一致即跳变。无状态栏时 `statusVisible = false`，`restore()` 不会 `show(statusBars())`，padding 全程为 0、无 `0 → H` 变化，中间态等于最终态，故正常。

`ImageGalleryUiTest.kt:698` 只在查看器消失后断言静态缩略图，从未断言关闭转场的最后一帧，所以 CI 一直没抓到。

## Decision

**不再隐藏状态栏**：`GalleryWindow.hide()` 改为只 `hide(WindowInsetsCompat.Type.navigationBars())`，状态栏在进出查看器期间全程可见。于是 `statusBarsPadding()`、`headerHeight`、`LazyColumn` 的 `contentPadding.top` 恒定，`destination` 取到的就是最终位置，末尾不再存在「回归」这一步。底部导航栏仍按沉浸式隐藏 / 恢复——它的变化不移动列表内容（`contentPadding.bottom` 是硬编码 `180.dp`），与用户「无状态栏时正常」的实测一致。

配套处理状态栏图标颜色：`KudoTheme.kt:63` 在浅色主题下设 `isAppearanceLightStatusBars = true`（深色图标），而查看器背景是 `Color.Black.copy(alpha = scrim)`，深色图标在黑底上不可读。`GalleryWindow` 保存进入前的 `isAppearanceLightStatusBars`，`hide()` 置 `false`（浅色图标）、`restore()` 恢复原值；深色主题下原值本就是 `false`，无变化。

`restore()` 与 `restoreAndAwaitLayout()` 保留：状态栏从未隐藏，`show(statusBars())` 与 `statusVisible` 判定成为 no-op，等待逻辑只为底部导航栏服务，**不新增任何等待**。`GalleryTransition.kt`、`ImageGallery.kt`、`RichContent.kt`、`TopicPost.kt` 以及 `origin` / `destination` 计算、240ms 动画、`clear()` 时序全部不动。

## Existing note audit

按 `状态栏` / `statusBars` / `systemBars` / `图片查看器` / `归位` / `GalleryWindow` 检索 `.agents/notes/`：[当前图片与来源位置之间的缩放过渡](../feature/2026-10-09-image-origin-animation.md)部分重叠，其「避免隐藏系统栏改变坐标」「返回先恢复系统栏」两处措辞已就地更新为「底部导航栏」，几何与转场契约不变；[全屏手势](../feature/2026-10-09-image-viewer-motion.md)沿用系统栏还原的描述同步收窄为底部导航栏，手势与变换逻辑不动；[编辑器工具栏与图片进度](./2026-10-15-editor-toolbar-and-gallery-progress.md)只涉及加载进度，无重叠。方案 C 的 `2026-12-04-image-gallery-close-layout-stability.md` 与 B' 的 `2026-12-04-image-gallery-live-closing-destination.md` 已分别随反向提交回退、按用户要求丢弃而删除，无过时提案需归档。

## Alternatives considered

- **方案 T：末尾一次性补正 + 短下滑补间** — 不改系统栏，240ms 后再读一次锚点，把阶跃摊平成约 100ms 平移；或把 240ms 切成 180+60 以保持总时长。能修，但要新增 state 与补间，且采样点提前会缩小布局稳定余量；本方案从根上消除 inset 变化，零补间零采样，放弃。
- **方案 C：等布局 / insets 稳定后再取 `destination`** — 已实机验证会污染帖子返回的一镜到底动画，由 `5fd6d0d3` 反向提交回退，禁止重试。
- **B'：借鉴一镜到底每帧实时读源锚点** — 用户明确否决「无需借鉴一镜到底动画」，且需改 `GalleryTransition.kt` 的帧输入。
- **A：把 `galleryBottomInset` 计入 `WindowInsets.navigationBars`** — 方向错：`110.dp` 是 `bringIntoView` 的底部请求区余量，偏上量来自顶部状态栏引起的 `contentPadding.top` 变化；给 `bounds.top` 硬加 H 也会随挖孔 / 横屏 / 厂商不同而过补偿。
- **完全不隐藏系统栏（连底部导航栏也不隐藏）并删掉整个 `GalleryWindow`** — 更彻底，但沉浸式损失更大、删代码面更广；用户只要求状态栏不隐藏，故只改 `hide()` 的类型。

## Consequences

- **收益**：归位终点即最终位置，末尾无阶跃；零额外关闭时长、零采样、零等待、不碰转场绘制与手势；`galleryMotionEnabled = false` 分支无需特殊处理；不会重演方案 C 污染帖子一镜到底的问题，关闭流程反而更短更稳。
- **代价**：查看器期间状态栏（时间 / 电量 / 通知图标）常驻，沉浸式下降。查看器顶部没有控件（只有居中图片、加载与失败提示；底部信息栏用 `navigationBarsPadding()`，操作菜单是居中 `Dialog`），黑底绘制到状态栏之后不遮挡交互；edge-to-edge 下窗口原点不变，归位坐标系不受影响。
- **已知上限**：`KudoTheme` 的 `SideEffect` 会在主题重组时重写 `isAppearanceLightStatusBars`，若查看器打开期间发生主题 / 显示设置变更，浅色主题下图标可能短暂回到深色；正常进出由 `DisposableEffect` 的 `hide()` / `restore()` 保存恢复。`restoreAndAwaitLayout()` 里 statusBars 相关判定现为 no-op，保留以免改动既有等待时序，属可日后清理的冗余。
- 后续若真机仍见跳变，优先排查底部导航栏恢复与 `bringIntoView` 滚动惯性，不要重新引入「隐藏状态栏」或「等布局稳定」。

## Verification

`git diff --check` 与 `npm run verify-notes` 通过。本机只有 JDK 8、无 Android SDK，未执行 Gradle 编译、androidTest 与真机回归；编译由 CI 确认。真机验收：浅色 / 深色主题下状态栏图标在黑底上可读、进出查看器状态栏不闪；点图返回末尾无跳变；帖子返回的一镜到底动画位置正常；底部导航栏仍按沉浸式隐藏 / 恢复；前几轮弹窗与回复面板手感不受影响。
