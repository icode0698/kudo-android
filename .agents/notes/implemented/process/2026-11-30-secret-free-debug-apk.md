# Agent Note: 无密钥调试 APK 云打包

Status: implemented

## Problem

用户只需要一个能装到手机上的 APK，不想接触任何 Repository Secrets；Fork 仓库运行带签名门禁的手动 Release 工作流时，因四个 Release Secrets 为空被前置检查拦住。参考的普通 Android 项目只用 `assembleDebug` 就能产出 APK，但 Kudo 还依赖 Rust 生成的原生 DoH 库，不能照搬最简配置。

## Decision

`.github/workflows/build-apk.yml` 改为无密钥的 `Android Debug APK`：推送 `main` 自动运行，同时保留 `workflow_dispatch`，输入参数 `version` 默认 `1.0`、可改成 1–3 段数字。工作流只执行 `:app:assembleDebug`，使用 runner 自带 Android 默认调试证书，完全不引用 `secrets.*`、不传 `sentryCiUpload`、不调用 `prepare_release.py`、没有 publish 作业。

版本不再走 Tag 格式的 `release_version.py`，而在工作流内把 `version` 拆成 1–3 段数字并映射到 versionCode：`major×1000000 + minor×1000 + patch + 1`，默认 `1.0` 得到 `1.0 / 1000001`。这样保留可修改性，同时避免改了 versionName 却忘记提升 versionCode 导致覆盖安装失败。因为 `preBuild` 依赖 `buildDoh`，工作流必须安装 Android SDK 36、Build Tools 35.0.0、NDK 27.0.12077973、CMake 3.22.1 与 Rust 1.96.1 的 `aarch64-linux-android` 目标；这一步比参考配置多，但省略会导致原生库编译失败。产物为 `app/build/outputs/apk/debug/app-debug.apk`，包名 `com.kudo.android.debug`，作为 14 天有效期的 artifact 上传，run summary 给出 SHA256。

该方案取代同日的[手动签名 Release APK](../../archived/process/2026-11-30-manual-release-apk.md)：不再要求用户配置或理解密钥，也不再生成正式签名身份。`docs/BUILDING.md` 的对应章节同步改为调试包说明，并明确 CI 默认调试证书与本机自定义 Debug 签名不能互相覆盖。

## Existing note audit

检索非归档的 Actions 与发布笔记：[签名与 Tag 发布](2026-10-08-signing-and-tag-releases.md)部分重叠，保留其版本映射规则与 Tag 发布边界，本方案不读取签名 Secrets；[Actions 运行保留与主分支提交检查](2026-10-15-actions-retention-and-main-validation.md)部分重叠，保留 14 天产物保留与 Tag 缓存边界；[仅 CI 构建上传 Sentry 符号映射](2026-11-08-ci-only-sentry-mappings.md)保留「只有 Tag 正式构建上传」的边界，调试包完全不启用该插件。旧的无密钥前置方案已归档，由本篇接管。

## Alternatives considered

- 保留 Release 工作流并让用户配置四个 Secrets：能产出正式包名的 APK，但用户明确不想接触 Secret，且 Fork 仓库无法继承原密钥；放弃。
- 给 Release 构建传入 Android 默认调试证书路径：能得到 `com.kudo.android` 包名且无需用户密钥，但项目约定 Release 缺少正式签名必须失败，不能静默回退 Debug 证书；放弃。
- 照搬参考项目的最简 `gradle assembleDebug`：配置最短，但 Kudo 的 `buildDoh` 任务会因缺少 NDK/CMake/Rust 失败；保留必要工具链步骤。
- 继续使用新生成的自签名 Release 证书：曾按用户选择生成并写入 Secrets，但它与原正式版签名不同、不能覆盖安装，且重新引入 Secret 依赖；由本篇取代。

## Consequences

任意 Fork 仓库推送 `main` 或手动点击即可得到可安装的调试 APK，无需密钥和额外权限。代价是包名为 `.debug`、使用默认调试证书，不能覆盖用自定义 Debug 签名安装的开发版，也不能更新原正式版；它不创建公开 Release、不上传 Sentry mapping，App 的更新检查看不到它。首次运行要安装并编译 Rust 原生库，耗时明显长于参考项目。

## Verification

新增 `scripts/tests/test_manual_apk_workflow.py`，7 项测试覆盖：`main` 推送 + 手动触发且无 Tag/PR/定时触发、工作流完全不出现 `secrets.` / Sentry / 正式签名脚本 / 发布作业、版本校验与 Gradle 参数、NDK/CMake/Rust 早于编译、构建 shell 只调用 `assembleDebug` 且参数固定、产物路径与 SHA256 summary、所有外部 Action 固定为完整提交 SHA。本轮 7 项全部通过，两个工作流 YAML 解析通过。云端真实构建与手机安装尚未执行，需在目标仓库推送后验收。

[历史快照：手动云端打包正式 APK](../../archived/process/2026-11-30-manual-release-apk.md)

[签名正式 APK 工作流与一键密钥配置](2026-11-30-signed-apk-workflow-and-setup.md)新增独立的签名 Release 入口，本笔记的无密钥 Debug 入口保持不变、两者并存。
