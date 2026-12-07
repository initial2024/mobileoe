# 界面接入待办（给收尾的对话看）

后端已经接好，下面是还没写的界面。原则：新组合件放进**新文件**，对共享文件只做“插一行调用”，减少冲突和编译风险。所有组合件用 Material3，不要用图标库（用文字 + / × 代替）。

## 1. 新文件 `ui/ChatExtras.kt`（包 `app.mobilemoe.chat.ui`）

| 组合件 | 签名 | 要点 |
|---|---|---|
| `ContextMeter` | `(usage: ContextUsage, warnPercent: Int, busy: Boolean, onClick: () -> Unit)` | 一行文字“上下文 3.2k / 8k · 40%”加 3dp 的 `LinearProgressIndicator(progress = { ... })`；`usage.level(warnPercent)` 为 WARN / FULL 时变色并显示“点这里压缩”；`busy` 时显示“压缩中…” |
| `ContextDialog` | `(usage: ContextUsage, conversation: Conversation?, generating: Boolean, compressing: Boolean, calibrator: TokenCalibrator, onCompress: (Boolean) -> Unit, onDismiss: () -> Unit)` | `AlertDialog`：`usage.rows()` 逐行显示（`row.label(true)` + tokens）；窗口大小；本对话累计提示词 / 生成 tokens（`conversation.promptTokensTotal()`、`generatedTokensTotal()`、`replyCount()`、`averageDecodeTps()`）；校准系数 `calibrator.tokensPerAsciiChar()` / `tokensPerOtherChar()` / `observations()`；`compressionLog` 最近 3 条；两个按钮“智能压缩”→`onCompress(true)`、“快速压缩”→`onCompress(false)`，生成中禁用 |
| `AttachButton` | `()` | “＋”按钮 + `DropdownMenu`；`rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments())` 的回调调用 `context.moe.attachments.add(uris)`；菜单项：文件 `arrayOf("*/*")`、图片 `arrayOf("image/*")`、视频（只能读字幕）`arrayOf("video/*","application/x-subrip","text/vtt")` |
| `AttachmentBar` | `(items: List<PendingAttachment>, onRemove: (Long) -> Unit)` | 横向滚动的小标签，按 `state` 变色（LOADING / READY / FAILED），带 × ；失败项下方用红色小字显示 `message` |
| `AttachmentChips` | `(list: List<AttachmentRef>)` | 用户气泡上方的“📎 名称 · N 字”标签 |
| `ToolCallCard` | `(m: ChatMessage)` | `ToolRegistry.parseCall(m.content)` 取名称和参数，显示“🔧 调用工具：calculator {…}”；`call.before` 非空时先用 `MarkdownText` 显示 |
| `ToolResultCard` | `(m: ChatMessage)` | 内容取 `substringAfter(":\n").substringBefore("\n\nUse this result")`，小号灰色卡片 |
| `FoldedMessage` | `(m: ChatMessage)` | 已压缩消息折成一行灰色小字（前 60 个字符） |
| `SummaryBanner` | `(summary: String, foldedCount: Int)` | 列表上方的细条“已压缩 N 条早先消息 · 点击查看摘要”，点开展开摘要文字 |

## 2. 新文件 `ui/DownloadSection.kt`

`@Composable fun DownloadSection()`：从 `context.moe.downloader` 取状态 `state.collectAsStateWithLifecycle()`。
- 卡片标题“一键下载模型”。
- `ModelCatalog.ENTRIES` 做三个选择芯片（点一下把仓库名填进输入框），再加一个“仓库名”输入框（`downloader.lastRepo` 为初值）。
- “Token”输入框（`PasswordVisualTransformation`）和“镜像地址”输入框，分别读写 `downloader.token` / `downloader.endpoint`；旁边一个“用 hf-mirror.com”小按钮。
- 按钮：未运行时“一键下载”→`downloader.start(repo)`；运行中“暂停”→`downloader.cancel()`。
- `DownloadState.Working` 显示文件名、`fileIndex/fileCount`、`LinearProgressIndicator`、`done/total`（用现有的 `formatBytes`）和速度；`Done` 显示绿色文字；`Failed` 显示红色文字并带“知道了”→`downloader.dismiss()`。
- 提示：模型许可是非商用，需要先在模型页同意协议并创建读权限的 Token。

## 3. 新文件 `ui/FeatureSettings.kt`

`@Composable fun FeatureSettingsSection()`，用 `context.moe.settings`（`flow` 读、`update { it.copy(...) }` 写），风格照 `SettingsScreen` 里现有的 `Row + Switch`：
- 开关“显示上下文用量条”（`showContextBar`）
- 开关“自动压缩”（`autoCompress`）+ 滑块“压缩阈值 %”（`compressThreshold`，50 到 95）
- 滑块“压缩时保留最近几条消息”（`keepLastMessages`，2 到 10）
- 开关“工具调用（实验性）”（`toolsEnabled`），说明文字：小模型不一定会按格式调用，默认关闭

## 4. 对共享文件的“插一行”改动

**`ui/ChatScreen.kt`**
1. 状态区（`var logText` 之后）加：`var contextDialog by remember { mutableStateOf(false) }`、`val pending by app.attachments.items.collectAsStateWithLifecycle()`、`val compressing by controller.compressing.collectAsStateWithLifecycle()`、`val usage = remember(current, settings, input, pending) { ContextHelper.usage(settings, current, input, ContextHelper.readyRefs(pending)) }`；`import app.mobilemoe.chat.engine.ContextHelper`、`import app.mobilemoe.chat.attach.AttachState`。（变量名按文件里实际的写法对应：`current`、`settings`、`input`、`app` 如果叫别的名字请替换。）
2. 顶栏菜单“查看运行日志”后面加一项“上下文与 Token”→`contextDialog = true`。
3. `InputBar(` 调用的上方加：`if (settings.showContextBar) ContextMeter(usage, settings.compressThreshold, compressing) { contextDialog = true }` 和 `AttachmentBar(pending) { id -> app.attachments.remove(id) }`；`InputBar` 的 `canSend` 改成 `input.isNotBlank() || pending.any { it.state == AttachState.READY }`。
4. `InputBar` 内部，在 `OutlinedTextField(` 前加 `AttachButton()`。
5. `MessageItem` 开头（`val cs = MaterialTheme.colorScheme` 之后）加三个提前返回：`if (m.folded) { FoldedMessage(m); return }`、`if (m.kind == "tool_call") { ToolCallCard(m); return }`、`if (m.kind == "tool_result") { ToolResultCard(m); return }`。
6. `MessageItem` 的 USER 分支：气泡上方加 `AttachmentChips(m.attachments)`，气泡只在 `m.content.isNotBlank()` 时显示；外层改成 `Column(horizontalAlignment = Alignment.End)`。
7. `MessageList` 调用处的上方加 `SummaryBanner`（当 `current?.summary` 非空时）。
8. 文件末尾（删除确认对话框之后）加：`if (contextDialog) ContextDialog(usage, current, generating, compressing, app.calibrator, { smart -> controller.compress(smart) }) { contextDialog = false }`。

**`ui/ModelsScreen.kt`**：在“导入模型”卡片后面插入 `DownloadSection()`。

**`ui/SettingsScreen.kt`**：在 `SectionTitle("语音")` 之前插入 `SectionTitle("上下文与工具")` + `FeatureSettingsSection()`；并把“代码运行”小节里“本应用没有网络权限”那句改成“代码运行环境已禁止联网（应用只在下载模型时联网）”。

## 5. 文档里要改的说法（由合并窗口 B 处理，收尾窗口 A 不要碰）

`README.md`、`HANDOFF.md`、`docs/用户指南.md`：应用现在有 `INTERNET` 权限，**只用于下载模型**；对话和代码不联网。
