# Agent Note: 签名正式 APK 工作流与一键密钥配置

Status: implemented

## Problem

用户最终决定为长期手机使用配置正式签名，但要求**保留已有的无密钥调试包工作流**，签名包另建文件，两者互不干扰。此前 `build-apk.yml` 已被改成无密钥 Debug（见[无密钥调试 APK 云打包](2026-11-30-secret-free-debug-apk.md)），不能直接覆盖；Fork 仓库又不继承原项目的签名 Secrets，需要一套从生成身份到写入 Secrets 的可重复流程。

## Decision

新增 `.github/workflows/build-release.yml`，命名 `Android Signed Release APK`，**仅 `workflow_dispatch` 触发**，输入 `version` 默认 `0.4.1`、可改成 1–3 段数字。`build-apk.yml` 完全不动，继续提供无密钥 Debug。

2026-12-01 用户把签名包默认版本从 `1.0` 改为 `0.4.1`（versionCode 按公式 `4002`），明确接受低于此前 `1.0`（`1000001`）的 versionCode、不采用基数偏移方案；此默认值只影响手动签名包，Tag 发布与无密钥 Debug 不受影响。版本号是 Gradle 构建参数，与四个签名 Secrets 完全无关，改默认值不需要重配密钥——Secrets 只承载 keystore 与三组密码。

工作流在工具链安装前先检查四个签名 Secret 是否齐全（日志只打印变量名），随后 `prepare_release.py restore` 把 keystore 写到 `$RUNNER_TEMP`，`assembleRelease` 构建，`prepare_release.py package` 核对签名证书、包名 `com.kudo.android`、版本、非 debuggable 与单 `arm64-v8a` 并生成 SHA256，`always()` 步骤删除临时密钥，产物以 14 天 artifact 上传。不创建 GitHub Release、不传 `sentryCiUpload`、没有 publish 作业。Gradle 签名沿用 `app/build.gradle.kts` 的 `RELEASE_*` 环境变量映射，不写本地 `signing.properties`。

新增 `scripts/setup_release_signing.py` 做一次性配置：调用 `generate_signing.generate()` 生成新的正式与调试签名（拒绝覆盖已有身份），读取 `signing.properties` 的 release 四项，用仓库公钥经 PyNaCl `SealedBox` 加密后 PUT 到 `RELEASE_KEYSTORE_BASE64` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`。私钥、密码和 Base64 永不打印，日志只输出证书 SHA256 与仓库名。支持 `--dry-run`（只生成本地签名）与 `--repo`；token 取自本机已登录的 git 凭据。

`release_version.py` 增加 `parse_version(name, code_text)`：把 `1.0` 这类短版本号与显式 versionCode 组装成 `ReleaseVersion`，`prepare_release.py package` 的 `--tag` 改为与 `--version-name` / `--version-code` 互斥，使**手动包与 Tag 发布共用同一套验签**，同时保留原 `--tag vX.Y.Z` 路径不变。

## Alternatives considered

- 把 `build-apk.yml` 改成 Release 签名、删掉无密钥入口：能少一个文件，但用户明确要求两个入口并存，且调试包已被日常使用；放弃。
- 手动包也用 `vX.Y.Z` Tag 参数调 `release_version.py`：可直接复用验签，但不支持 `0.4.1` 这类短版本号；改为扩展 `parse_version`。
- 给 `0.4.1` 加 versionCode 基数偏移以超过已装的 `1.0`：能直接覆盖安装，但用户选择严格照公式算 `4002`、接受换设备或新装；不加偏移。
- 验签只比对签名、不检查包名与版本：省事，但无法发现「签了名却装不上/版本回退」的包；保留 `prepare_release.py package` 的完整门禁。
- 把 keystore Base64 明文交给用户手动填网页：不需要 PyNaCl，但增加泄露面与操作步骤；脚本直接加密写入并打印指纹。
- 复用 GitHub 上已有的四个 Secrets：曾写入过一套新签名，但本地私钥已清理、无法备份同一身份，且用户选择重新生成；覆盖写入并提示不可覆盖安装旧签名的包。

## Consequences

两个入口并存：无密钥 Debug 继续推送 `main` 自动产出，签名 Release 只在手动点击时产出。签名包与 Tag 正式版同签名同包名，可覆盖安装；签名身份是全新自签名证书，与原项目正式版签名不同，不能覆盖原正式包，也不进入公开更新检查基线。一键脚本会覆盖仓库现有四个签名 Secrets，运行前必须确认不再需要旧身份，并离线备份本地 `signing/` 与 `signing.properties`——丢失即无法再为同一身份签包。本次已生成并写入 `icode0698/kudo-android`，Release 证书 SHA256 为 `2b564d207eac3a6a42f05998ebebb2dcd16e7be0514e37c07a857d22028d4544`，可用 `apksigner verify --print-certs` 核对下载包。脚本同时生成一套 Debug 签名；本地 `assembleDebug` 因此会用自定义调试证书，与 CI 默认调试包签名不同、不能互相覆盖，如需一致应移走本地 Debug 配置。

## Verification

新增 `scripts/tests/test_setup_release_signing.py`（6 项：HTTPS/SSH origin 解析、非 GitHub origin 拒绝、密钥与口令读取、缺失 keystore 拒绝、Secrets 加密后上传且明文不入 payload、不改动调试工作流）与 `scripts/tests/test_signed_release_workflow.py`（8 项：调试工作流保持无密钥、签名工作流仅手动、Secrets 早于工具链检查、无 Sentry/发布作业、restore/build/verify/cleanup 契约、版本映射与非法输入、产物路径、Action 固定 SHA）。`test_prepare_release.py` 增加短版本号接受/拒绝与清单校验。本轮 34 项测试全通过，两个新脚本 YAML/Python 语法与 `npm run verify-notes` 待最终检查。云端真实构建与手机安装尚未执行，需推送后在 Actions 手动触发验收。

[无密钥调试 APK 云打包](2026-11-30-secret-free-debug-apk.md)保留其 Debug 入口决定；[签名与 Tag 发布](2026-10-08-signing-and-tag-releases.md)保留版本映射与公开 Release 边界。
