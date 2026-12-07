# 从这里开始

日期：2026-12-01。这个包里是“我做完的”和“你发给我的”全部内容。我没有做完界面接入，下面把做到哪一步、接下来怎么做写清楚。

## 1. 文件

| 文件 | 内容 |
|---|---|
| `MobileMoEChat-merge-wip.zip` | **合并包（未完成）**。基础是另一个对话的 v2（`2_MobileMoEChat_1_.zip`），上面叠了我的 5 项功能的后端。里面有 `TASKS.md`、`docs/UI_INTEGRATION_TODO.md`、`docs/WINDOWS.md` |
| `everything-you-sent.zip` | 你发给我的全部文件，原样放进子文件夹，`MANIFEST.md` 说明每个是什么 |
| `my-earlier-deliverables.zip` | 我之前交付的所有东西：`mobilemoe-app-modules.zip`、`mobilemoe-addons.zip`、几份说明，以及开发时的完整 Java 工程和测试 |
| `START_HERE.md` | 本文件 |

输出目录里原来的 `mobilemoe-addons.zip`、`mobilemoe-app-modules.zip`、`README.md`、`HANDOFF.md`、`用户指南.md` 还在，是我之前的交付物，内容已被上面几个包取代，不用再看。

## 2. 合并包现状

- **做完且验证过的**：`tokens / tools / attach / download` 四个 Java 包（token 估算校准与用量统计、一键压缩的计划与摘要、计算器等三个工具、文件转文字、Hugging Face 下载器）。`sh tools/selftest/run-features.sh` 共 144 项检查全部通过，下载器用本地 HTTP 服务器测过断点续传、重试、校验、取消、错误码和令牌保护。
- **写完但没被编译器看过的**：Kotlin 接入。数据模型加字段、设置项、`PromptBuilder` 重写、`ChatController`（带附件发送、自动 / 手动压缩、工具调用循环、校准）、`ContextHelper`、`AttachmentManager`、`OcrPlugin`、`ModelDownloader`、`INTERNET` 权限、ML Kit 依赖，以及 `CodeRunner` 的离线保护。`python3 tools/verify_static.py` 结果 0 错误 0 警告。
- **没做的**：**所有界面**。所以现在装上 APK 也看不到新功能；后端已经接好，只差界面。详见 `TASKS.md`。
- **做不了的**：视觉模型（MobileMoE 没有视觉版本，`llama_main` 是纯文本 runner）；视频画面（只能读字幕文件）。图片和 PDF 通过 OCR 转成文字，代码已写，依赖和 API 全凭记忆。

## 3. 你的下一步，按顺序

1. **开一个新窗口 A，把界面接完**：附 `MobileMoEChat-merge-wip.zip`，粘 `docs/WINDOWS.md` 里的“共用背景”加“收尾窗口 A”。它会按 `docs/UI_INTEGRATION_TODO.md` 写三个新文件，并给三个共享文件各插几行。这一步让新功能真正出现在界面上，优先做。
2. **同时开窗口 B，叠加另外三个窗口的产物**：附 `MobileMoEChat-merge-wip.zip` 加 `everything-you-sent.zip` 里的 W2、W3、W5 压缩包，粘“共用背景”加“合并窗口 B”。A 和 B 名下文件不重叠，可以并行。B 还负责文档里“没有网络权限”的说法。
3. **把 A 和 B 的产物合到一起**：A 改的是 `ui/*` 三个文件，B 改的是 `.github`、`docs`、`KeepAliveService.kt`、`app/build.gradle.kts`、`README` 等，基本不冲突。你可以把两个窗口的 zip 都发给另一个对话（建 App 的那个，有 `HANDOFF.md` 的）让它合并，并运行 `python3 tools/diff_zip.py 旧.zip 新.zip` 看改了什么。
4. **编译**：推到 GitHub，Actions → Build APK（W3 的新工作流修好了原来的非法 YAML，原来的那个其实从没跑起来过）。把报错贴给任意一个窗口，用 `HANDOFF.md` §7 的提示词，让它逐个修，不要重写模块。
5. **真机验收**：按 `docs/TESTING.md`，再加新功能的条目（B 会补）。

## 4. 要留意的风险

- 应用现在有 `INTERNET` 权限，**只用于下载模型**。代码运行的 WebView 已经强制离线。首次编译前请确认 `exec/CodeRunner.kt` 里还有 `s.blockNetworkLoads = true`。
- OCR 用的是 ML Kit（`com.google.mlkit:text-recognition-chinese:16.0.1`），版本和 API 我凭记忆写的。如果它让编译失败，删掉 `attach/OcrPlugin.kt` 和 `app/build.gradle.kts` 里那一行，并把 `AttachmentManager.buildExtractor()` 里注册 OCR 的三行去掉，其余功能不受影响。
- 一键下载里 S / M 的仓库名（`facebook/MobileMoE-S-PTE`、`-M-PTE`）是按 L 的命名规律猜的，没有核对；L 的名字是另一个对话抓到的。下载需要先在模型页同意协议并创建读权限的 Token，许可是 FAIR Noncommercial Research（非商用）。
- 工具调用默认关闭，小模型不一定会按 `<tool_call>` 格式输出，需要真机试。
- 你发的那段关于二维码和邮件增量同步的汇报（`kango99w-temp-mail`、`orbit-admin-android`）属于另一个项目，我没有使用。
