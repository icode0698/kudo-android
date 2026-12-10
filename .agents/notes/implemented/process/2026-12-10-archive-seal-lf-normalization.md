# Agent Note: 归档笔记封印校验按 LF 归一化

Status: implemented

## Problem

`verify-archived-agent-notes.ts` 的 `sealOf` 直接哈希磁盘原始字节。Windows 上 `core.autocrlf=true` 会把工作树里的笔记 checkout 成 CRLF，而既有 `manifest.json` 的封印来自 LF 文本；于是内容未变也会报 `seal mismatch`，`npm run verify-notes` 在本地恒红。头部布局校验本来就先归一化 CRLF，只有封印哈希没有跟上。

## Decision

封印哈希现在按 UTF-8 读取文件，并把 `\r\n` / `\r` 归一化为 `\n` 后再算 SHA-256。Git 对象与 manifest 继续保存 LF 形式的文本哈希，归档笔记正文与 manifest 条目都不改动；脚本只消除跨平台换行差异，不改变封印的防篡改含义。

## Alternatives considered

- 改 `.gitattributes` 强制 `.agents/notes/** eol=lf`：能让工作树保持 LF，但要改动所有笔记的 checkout 行为，且对每个已有克隆都要重新归一化，影响面远大于校验脚本。
- 要求本地关闭 `core.autocrlf`：只修一台机器，新克隆或 CI 外环境仍会复现，不能作为仓库级门禁修复。
- 用 `verify-archived --write` 把 CRLF 字节写成新封印：会把同一份 LF 文本在 Windows / Linux 上生成两个不同封印，等于把平台差异固化进 manifest，反而削弱冻结语义。

## Consequences

Windows 与 Linux 对同一份归档笔记得到一致的封印判定，`npm run verify-notes` 不再因换行符误红。代价是封印校验依赖「笔记是合法 UTF-8 文本」这一项目既有约束；非 UTF-8 内容将按 UTF-8 解码，可能被替换字符改变哈希，属于项目格式外情况。归档正文仍不可改，若真实篡改正文，哈希仍会变化并被拒绝。

## Verification

`npm --prefix D:/appdev/kudo-android run verify-notes` 应在 Windows（`core.autocrlf=true`）上通过：`ok: 200 note(s) tree and relative links verified`、`ok: 200 note(s) verified`、`ok: 1 archived note(s) verified, 1 seal(s) in manifest`。`git diff --check` 同时通过。
