# Agent Note: 自适应启动图标与深色品牌反转

Status: implemented

## Problem

应用原启动图标是单张 108dp 旧式矢量图，黄色圆角方底烘焙在图内，不是 AdaptiveIconDrawable，也没有 monochrome 层。ColorOS 17 等系统在深色模式下只能整图压暗或按旧式图标处理，莫奈 / Flux 匹配壁纸颜色也拿不到单色层；同时 `Theme.Kudo` 固定浅色窗口背景，系统深色下进入 Compose 前可能闪白。`ic_kudo` 还被启动变形、关于页、桌面快捷方式和通知复用，直接改动会连带破坏这些位置。

## Decision

启动入口改为新资源 `mipmap-anydpi-v26/ic_launcher.xml`：背景层 `#FFB003`、前景层沿用原 K + 圆点并绕 (54,54) 缩放 0.82 留出 66dp 安全区、monochrome 层保持同几何并让圆点使用 55% 透明度。原 `ic_kudo` 文件、启动变形绘制、关于页品牌图与快捷方式后备保持不动；桌面小图标引用由清单 `android:icon` / `android:roundIcon` 指向 `@mipmap/ic_launcher`。

深色模式采用方案 A「品牌反转」：`mipmap-night-anydpi-v26/ic_launcher.xml` 引用深灰渐变背景（`#33343B → #15161A`，左上到右下）与品牌黄 K、白色圆点前景；monochrome 层共用。Android 没有官方“深色自适应启动图标”API，此 night 资源能否被 ColorOS 桌面在深浅切换时重新解析并刷新缓存需真机确认，若桌面不读取则仍由已具备的分层和 monochrome 层供系统重绘或取色兜底。

`values-night/styles.xml` 为 `Theme.Kudo` 提供深色窗口背景 `#101113`、非浅色状态栏图标与 `Theme.Material.NoActionBar` 父主题，供 `MainActivity` 启动后及 `MiniAppActivity` 冷启动使用。音乐前台服务通知的 smallIcon 从旧式彩色矢量 `ic_kudo` 改为项目统一的自适应彩色资源 `ic_notification_color`，避免满幅黄底经系统 alpha 遮罩变成色块，并与其他消息 / 下载通知保持一致。

## Existing note audit

[统一使用彩色自适应通知图标](../bug-fix/2026-10-15-unified-adaptive-notification-icons.md)继续负责通知资源 `ic_notification_color` 与 `ic_notification`，本次只新增启动图标并把音乐通知 smallIcon 对齐到该彩色自适应资源，未改动通知资源本身。
[启动品牌连续变形与系统图标衔接](2026-10-20-brand-launch-morph.md)继续以 `ic_kudo` 作为变形终态；本次保留该文件，只改变桌面启动图标入口。
[关于入口归拢与双品牌页头](2026-10-10-about-settings.md)继续使用 `ic_kudo`，本次不引入应用内品牌图跟随深浅色切换。

## Alternatives considered

- 直接把旧 `ic_kudo` 改成自适应图标或改配色：改动面最小，但会同时影响启动变形、关于页、快捷方式和通知，且满幅圆角黄底会遮挡 K 并在圆形遮罩下被裁切；因此保留原图、另建新资源。
- 只提供浅色自适应图标并依赖 ColorOS 自动生成深色版：实现简单，但生成配色不可控、无法保留「黄 K + 白点 + 深灰底」品牌反转关系；因此增加 night 版作为显式方案，同时保留 monochrome 层作为系统取色兜底。
- 用 `drawable-night` 直接覆盖同一组图层引用：也能被系统解析，但将深色选择埋在图层解析中，桌面若按 night 配置查找启动图标入口不够直观；采用显式 `mipmap-night-anydpi-v26`，便于测试分别加载深浅 icon。
- 让关于页品牌图跟随应用内深浅色：可在应用内保持一致，但这会新增 `ic_kudo_dark` 与 Compose 主题分发，超出本次启动图标范围，留待单独确认。

## Testing

本机仅有 JDK 8 且无 Android SDK，Gradle 构建由仓库 GitHub Actions `assembleDebug` 验证；新增 `LauncherIconTest` 覆盖自适应结构、浅色配色、夜间反转配色、前景与单色层安全区（按 66dp 圆校验）、单色圆点 55% 透明度，以及 `Theme.Kudo` 在浅色 / 夜间下的窗口背景与状态栏图标。`BrandSplashTest` 的启动图标断言同步改为 `R.mipmap.ic_launcher`。资源几何按原图 108 画布重新计算：整体包围盒 26–82 / 27–81 居中，缩放 0.82 后最远点距中心 31.9 ＜ 33。ColorOS 17 真机上的「深色模式自动切换深色图标」与 Flux 莫奈取色效果仍需真机截图验收。

## Consequences

浅色与深色桌面图标共享同一几何和 monochrome 层，浅色视觉与原图标接近，深色在系统按 night 解析时呈品牌反转配色。ColorOS 桌面是否对已安装应用在深浅切换时自动刷新 night 图标取决于桌面实现，不能由应用单方面保证；monochrome 取色与系统自动重绘作为兜底。`ic_kudo` 保留意味着旧版启动动画、关于页、快捷方式后备和通知资源均无需迁移。
