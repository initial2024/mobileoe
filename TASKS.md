# 任务清单：已完成 / 未完成

状态日期：2026-12-01。基础是另一个对话做的 `MobileMoEChat.zip` v2（110 个文件），我在上面叠加了下面第 A 部分。

## A. 本轮我负责的 5 项功能

| 功能 | 逻辑层（Java，已验证） | Kotlin 接入（未被编译器看过） | 界面 | 状态 |
|---|---|---|---|---|
| token 统计 | `tokens/TokenCalibrator`（用真实 prompt_tokens 校准估算）、`ContextUsage`（用量明细） | `TokenEstimator.counter`、`MoEApp.calibrator`、`ContextHelper`、`ChatController` 每轮后校准；`Conversation` 的累计统计方法 | **没做**：上下文用量条、明细对话框 | 后端完成，界面待做 |
| 一键压缩上下文 | `tokens/ContextCompressor`（计划、摘要提示词、本地快速摘要、清理） | `ChatMessage.folded`、`Conversation.summary/compressionLog`、`PromptBuilder` 带摘要、`ChatController.compress(smart)` 与自动压缩 | **没做**：压缩按钮、折叠消息显示、自动压缩开关 | 后端完成，界面待做 |
| 附件（文件） | `attach/AttachmentExtractor`（txt、代码、html、字幕、csv、docx、xlsx、pptx、odt）、`AttachmentPrompt`（按 token 预算分配并从中间截断） | `AttachmentRef`、`ChatMessage.attachments`、`PromptBuilder` 渲染附件、`AttachmentManager`、`ChatController.send` 带附件 | **没做**：输入框旁的 +、附件条、气泡里的附件标签 | 后端完成，界面待做 |
| 附件（图片 / PDF） | 插件接口 | `attach/OcrPlugin.kt`（ML Kit 中英文 OCR；PDF 逐页渲染再 OCR），Gradle 加了 `text-recognition-chinese:16.0.1` | 同上 | 代码写完，**依赖和 API 全凭记忆**，编译失败时删掉该文件和那一行依赖即可 |
| 附件（视频） | — | — | — | **做不了**：模型是纯文本，视频只能读字幕文件（.srt / .vtt）。选视频会提示 |
| 视觉模型 | — | — | — | **做不了**：MobileMoE 没有视觉版本，`llama_main` 是纯文本 runner |
| 模型一键下载 | `download/HfClient`、`HfDownloader`（断点续传、重试、sha256 校验、空间检查、令牌只发给 API 主机不发给 CDN）、`ModelFiles`、`ModelCatalog` | `ModelDownloader`、`ModelRepository.adoptFolder`、`MoEApp.downloader`、清单加 `INTERNET` 权限 | **没做**：模型管理页的“一键下载”卡片 | 后端完成，界面待做。S / M 的仓库名按命名规律写的，未核对 |
| 工具调用（实验性） | `tools/*`：计算器、日期时间、单位换算，`<tool_call>` 协议解析、超时执行 | `AppSettings.toolsEnabled`（默认关）、`ChatController` 最多 3 轮的调用循环、`ChatMessage.kind` | **没做**：设置里的开关、工具调用 / 结果卡片 | 后端完成，界面待做 |

附带的安全改动：`exec/CodeRunner.kt` 的 WebView 加了 `blockNetworkLoads = true`（应用现在有 INTERNET 权限，代码运行沙箱必须保持离线），`run()` 加了 try/catch。

## B. 验证情况

- Java 逻辑层：`sh tools/selftest/run-features.sh`，**144 项检查全部通过**，其中下载器用本地 HTTP 服务器测过：断点续传、服务器不支持 Range、连接中断恢复、sha256 不符、取消、401 / 403 / 404、令牌不发给 CDN、路径穿越、空间不足。
- `python3 tools/verify_static.py`：0 错误 0 警告（合并树）。
- **Kotlin / Compose 从未被编译器看过**，也没在真机跑过。我写的 Kotlin 补丁、`ContextHelper`、`AttachmentManager`、`OcrPlugin`、`ModelDownloader` 都在此列。

## C. 没完成（按建议顺序）

1. **界面接入**（最大的一块）：见 `docs/UI_INTEGRATION_TODO.md`，里面有每个插入点的锚点和每个组合件的签名。
2. 把 W2 / W3 / W5 三个窗口的产物叠上去（见 `START_HERE.md` 第 4 步）。
3. 更新 `README.md`、`HANDOFF.md`、`docs/用户指南.md` 里“应用没有网络权限”的说法：现在有 INTERNET，但只用于下载模型；设置页“代码运行”小节里也有这句话。
4. 把 `tools/selftest/run-features.sh` 加进 CI 的静态检查任务。
5. 编译一次，修错；真机验收。
6. Phase 2（等上面都稳了再做）：消息编辑 / 删除 / 分支、对话搜索、国际化。
