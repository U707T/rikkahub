---
name: publish-release
description: Use this skill when users request to publish an release update.
---

# Publish Release

请基于 git log 生成更新日志，然后打 tag 触发 CI 构建发布。

构建和上传由 `.github/workflows/release.yml` 完成：推送 `x.y.z` 格式的 tag（不带 v）后，CI 会构建
GitHub 渠道 APK，校验签名后**直接发布正式 Release**（`draft: false`），附件是
`rikkahub-<版本号>-arm64-v8a.apk` 和 `mapping-<版本号>.zip`。

本分支不发布到 Google Play（`d164657` 起已移除上传步骤），本地也不需要构建或上传 APK。

推送用 `origin`（`https://github.com/U707T/rikkahub.git`）。本机 `gh` 未登录过该仓库时，
所有 `gh` 命令都要带 `-R U707T/rikkahub`。

## 更新日志

- 查看从上一次 release tag 到当前 commit 的修改
- 总结更新内容并生成更新日志，BUG 修复和 UI 调整尽可能合并，确保总更新日志条目数量不超过 10 条
- 日志中避免出现技术名词
- 每条只写一句话，说清核心功能即可；不要附带同一功能的次要行为、交互细节或提示类改动（如「多张图片左右滑动切换」「为空时显示提示并可跳转设置」），这些直接省略
- 功能条目中文不超过 20 个字，英文同样简短；合并的 BUG 修复/UI 调整条目可以例外，但只列问题本身

使用以下格式:

```markdown
更新内容:

- xxx
- xxx

Updates:

- xxx
- xxx
```

(双语更新日志)

## 流程

1. **检查版本号**：读取 `app/build.gradle.kts` 里的 `versionName` 和 `versionCode`。`versionName` 不能和已有 tag
   重复，`versionCode` 必须比上一个版本大。不满足就先改版本号再走发布。
2. **检查代码已推送**：工作区干净，且当前 HEAD 已经在 `origin/master` 上（`git fetch origin` 后 `git status`
   不显示 ahead）。tag 打在未推送的提交上，CI 构建出来的就不是用户以为的那份代码。
3. **生成更新日志**并确认内容。
4. **打 tag 并推送**（会直接产生公开 Release）：
   ```bash
   git tag <版本号>
   git push origin <版本号>
   ```
5. **等待 CI**：用 `github(action="ci", run="latest")` 或
   `gh run list -R U707T/rikkahub --workflow release.yml` 找到这次运行，等它结束。
   - 失败时先看失败步骤：`Verify APK signature` 失败说明签名材料或密钥有问题，`Check version` 失败说明 tag 与
     `versionName` 不一致。修好后**向前**发一个新版本（升 `versionCode`/`versionName` 再打新 tag），不要删 tag 重打。
6. **填写更新日志**：确认 Release 已发布、附件齐全（`rikkahub-<版本号>-arm64-v8a.apk` 与
   `mapping-<版本号>.zip`，非 0 字节），再把更新日志写进去：
   ```bash
   gh release edit <版本号> -R U707T/rikkahub --notes-file <日志文件>
   ```
7. **验收**：`github(action="release-info", tag="<版本号>", assets=[...], prerelease=false)` 应返回 `ok: true`。
