# Agent Note: 手动云端打包正式 APK

Status: implemented
Archived: 2026-11-30

## Problem

本机没有 JDK 17 与 Android SDK，无法本地编译验证；现有 `release.yml` 只在推送 `vX.Y.Z` Tag 时构建并公开发布，不能针对任意提交取一个可安装的正式包。用户要求只用 GitHub Actions 打包 APK，且明确选择「仅手动触发」「只做 Release」。

## Decision

新增 `.github/workflows/build-apk.yml`，触发方式只有 `workflow_dispatch`，参数 `version_tag`（`vX.Y.Z`）与可选的 `run_checks`，没有 `push` / `pull_request` / `schedule` 触发，也没有 publish 作业。版本由 `release_version.py` 校验并映射为 versionName / versionCode，沿用与 Tag 发布相同的映射规则。

手动包使用与正式发布相同的四个签名 Secrets，先在工具链安装前检查四项是否齐全，日志只打印缺失的变量名；密钥通过 `prepare_release.py restore` 写入 `$RUNNER_TEMP`，构建与验签后由 `always()` 步骤删除。`icode0698` 仓库拿不到原正式密钥，因此用 `generate_signing.py` 生成了一套独立签名并写入该仓库的四个 Secrets，Release 证书 SHA256 为 `da12147af3681a82896f8451740945b94883fa15f5669d5eab1e2277ab1d64a0`；这套新身份与既有公开正式版不同，不能覆盖安装。Gradle 只执行 `:app:assembleRelease`，不传 `sentryCiUpload`，因此不应用 Sentry 插件、不上传 mapping，也不需要 Sentry 凭据。APK 必须通过 `prepare_release.py package` 的证书、包名、版本、单 arm64-v8a 和非 debuggable 校验，才复制成 `kodo_<版本>_release_arm64-v8a.apk` 并生成 SHA256；产物作为 14 天有效期的 Actions artifact 上传，并写入 run summary。

工具链版本、缓存键与固定 SHA 的 Action 均与 [Tag 发布](2026-10-08-signing-and-tag-releases.md)一致，复用同一批原生工具链和依赖缓存。依赖缓存只在 `main` 上的手动触发且未命中时保存，其他分支不写入分支级缓存，避免污染默认分支缓存的可见性。可选的 `run_checks` 默认关闭：打包入口不因为 JVM 时序夹具偶发失败而拿不到包；需要完整门禁时再显式勾选，完整门禁仍由 Tag 发布执行。

`docs/BUILDING.md` 增加手动打包章节，说明触发入口、参数、Secrets、产物位置、14 天保留期与「不创建 Release / 不更新公开版本检查基线」的边界；Fork 仓库必须单独配置 Secrets。

## Existing note audit

检索非归档的 Actions 与发布笔记：[签名与 Tag 发布](2026-10-08-signing-and-tag-releases.md)与[Actions 运行保留与主分支提交检查](2026-10-15-actions-retention-and-main-validation.md)部分重叠，保留其签名、版本映射、缓存与门禁边界，本方案只补充手动构建入口；[仅 CI 构建上传 Sentry 符号映射](2026-11-08-ci-only-sentry-mappings.md)保留「只有 Tag 正式构建启用上传」的边界，手动包明确不传开关。无同主题重复或被取代的笔记。

## Alternatives considered

- 新增 Debug 构建：无需签名 Secrets、配置最少，符合零凭据打包的直觉，但产物是 `.debug` 包名且不能覆盖正式版；用户选择只做 Release，因此不保留 Debug 分支。
- 在 `release.yml` 上直接增加 `workflow_dispatch`：能少一个工作流文件，但会混用 Tag 专属的 Sentry、更新日志与公开发布步骤，手动运行容易误发 Release；独立工作流让发布边界保持机械可检查。
- 手动触发同时监听 `main` 推送：每次提交都有可下载包，但与现有 Tag / main 缓存构建重复消耗配额，用户明确选仅手动。
- 默认运行完整 JVM / Lint：能更早发现回归，但历史时序夹具失败会阻断打包，且 Tag 发布已有完整门禁；改为显式勾选。
- 使用新增的独立缓存键：避免与现有工作流互相覆盖，但会重复下载 800 MiB 级工具链；复用相同键并只在 main 保存。

## Consequences

任意提交都能在 Actions 页面取得带正式签名且经过验签的 APK，不依赖本机开发环境；代价是仓库必须保管四个签名 Secrets，Fork 需要重复配置，且每次手动运行仍要下载未命中的依赖与工具链。手动包不上传 Sentry mapping，崩溃记录无法关联该包的混淆栈；它也不创建公开 Release，App 的更新检查看不到它。可用 `run_checks` 补跑本地等价门禁，但不能替代 Tag 发布的公开验收。

## Verification

新增 `scripts/tests/test_manual_release_workflow.py`，8 项契约测试覆盖：仅手动触发且无 publish 作业、签名 Secrets 缺失或空白时在工具链安装前失败且不打印密钥、版本 Tag 与 Gradle 参数传递、完全不出现 Sentry 变量且构建 shell 不传 `sentryCiUpload`、原生工具链与 Tag 发布一致、缓存键复用且只有 main 保存、产物只含 APK 与 SHA256、可选检查必须显式开启。本轮 8 项全部通过；两个工作流通过 YAML 解析。云端真实构建、签名验签与产物下载仍需在配置好 Secrets 的仓库中手动触发一次验收。
