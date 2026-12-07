# MobileMoE Chat — 交接说明（HANDOFF）

更新：2026-11-30

## 1. 一句话状态
功能源码已按计划写完（Kotlin 36 个文件 / 约 6754 行，Java 辅助类 6 个 / 约 644 行），但**从未在 Android 工具链上编译、从未在真机上运行**——写它的沙箱没有 Android SDK、Kotlin 编译器和网络。沙箱里能验证的部分已验证（见 §4）。

## 2. 还有多少没完成
### A. 必须由有 Android 环境的人做（占剩余工作的大头）
1. **编译一次**：GitHub Actions（Actions → Build APK → Run workflow）或 Android Studio。Kotlin / Compose 部分从未被编译器看过，预期会有少量编译错误（多半是 Compose API 小差异、遗漏 import、命名参数不匹配）。把报错贴给新会话逐个修即可。
2. **真机验证**（§5 清单）：从 `nativeLibraryDir` exec runner、stdout 的实际格式（回显 / `<|eot|>` / 统计行）、**多轮与 system 轮的聊天模板**（只有单轮是模型卡原文）、内存与速度。
3. 新增模块**更没验证过**：语音（系统 STT/TTS）、代码运行（JS 的 WebView；Python 的 Pyodide 是实验性的）、“引用原文件夹”（All-files access）。
4. Kotlin 单元测试（`app/src/test`）写了但没跑过；CI 里设为“不阻塞”，避免它们挡住 APK 的构建。

### B. 本会话刻意没做（用户说由另一个对话完成）
模型一键下载（含视觉/语言模型）、图片/视频/文件附件、token 统计、一键压缩上下文、工具调用。

### C. 我这边还能做、但没做
- 更强的离线语音：sherpa-onnx / whisper.cpp（本轮已做 Vosk + 系统本机离线识别 + 离线 TTS 声音选择）。
- 视频、视频通话：没做（视觉输入归另一个对话）。
- 消息编辑 / 单条删除 / 分支、对话搜索、i18n（文案写死中文）、`gradle-wrapper.jar`（二进制，CI 不需要）。
- 把 7 个界面矢量图标接到界面上（现在界面里仍用 emoji；资源已就位）、`android:roundIcon`。

### C2. 本轮（用户清单）完成情况
1. 离线语音模型（只改 `voice/*`）：完成源码。引擎抽象 `SttEngine` + 三个实现（系统 / 本机离线 / Vosk 反射）、`VoiceModelStore`（导入 Vosk 模型）、离线 TTS 声音选择、自包含面板 `VoiceModelsPanel`。**入口需要你在 SettingsScreen 加一行 `VoiceModelsPanel()`**；Vosk 需要加两行 Gradle 依赖（README「离线语音」）。
2. 代码运行器完善（`exec/CodeRunner.kt`）：完成源码。async JS、SQL（内存 SQLite）、串行执行、输出上限、Pyodide 诊断信息、`reset()`；对外接口不变。
3. 内置基准测试页：完成源码。新文件 `engine/Benchmark.kt`、`ui/BenchmarkScreen.kt`、`ui/Nav.kt`；**对共享文件只动了两处**：`ui/AppRoot.kt`（重写，新增 `Screen.BENCHMARK` 和 `Nav` 请求通道）、`ui/ModelsScreen.kt`（+1 个按钮）。
4. 正式图标与 `res/`：完成。`tools/make_icons.py` 生成全部；`docs/icon-512.png` 可预览。
5. Kotlin 单元测试：为本轮新增的纯逻辑补了 3 个测试文件（`VoiceLogicTest`、`CodeRunnerLogicTest`、`BenchmarkTest`），并有 Python 移植版 `tools/proto/test_logic_ports.py` 验证了期望值。
6. **等你的合并包**：到时候我先用 `python3 tools/diff_zip.py 我的上一版.zip 合并包.zip` 列出你改过的文件，再跑 `python3 tools/verify_static.py` 并逐个复查你改过的文件有没有编译风险（v2 检查器已针对合并场景加强：重复声明、缺依赖、缺权限、缺 import、`@Composable` 没导入、资源重复/缺失、非 core 图标等）。

### D. 架构上的限制（改不了，除非换集成方式）
- CLI runner **没有 KV 缓存复用**：每轮重新加载并处理整段历史。要真多轮会话需改用 JNI/AAR 的 session API。
- runner 的 `safe_printf` 会丢单字节不可打印 token（个别生僻字 / emoji 可能缺字）。
- 只有 temperature（0–1）。

## 3. 与另一个对话合并时的注意
- **我新增的文件（互不冲突）**：`voice/*`（VoicePrefs、VoskSupport、SttEngine、TtsVoices、VoiceModelStore、VoiceModelsPanel）、`engine/Benchmark.kt`、`ui/BenchmarkScreen.kt`、`ui/Nav.kt`、`exec/CodeRunner.kt`、`engine/PreflightCheck.kt`、`engine/LogcatFallback.kt`、Java 辅助类、`assets/pyodide_runner.html`、`tools/*`、`docs/*`、`keystore/`。
- **后加的两处小改动**：`engine/RunnerEngine.kt`（直接执行被拒时自动改用 `linker64`；`noteStartup`）、`MoEApp.kt`（安装崩溃记录，并把上次崩溃显示在运行日志里）；新文件 `CrashLog.kt`。
- **我改过的共享文件（容易冲突）**：
  - `ui/ChatScreen.kt`：InputBar（新增 `listening`/`onMic` 两个参数、🎤按钮）、MessageItem（新增 `onSpeak`）、顶栏菜单（语音对话模式 / 查看运行日志）、语音状态条、运行日志对话框、亮屏。
  - `ui/Markdown.kt`：CodeBlock 现在带“运行”按钮和输出区。
  - `ui/ModelsScreen.kt`、`ui/SettingsScreen.kt`、`data/ModelRepository.kt`（ModelInfo 新增 `linked`）、`data/Settings.kt`（AppSettings 新增 `voiceLang`、`autoSpeak`）、`MoEApp.kt`、`service/KeepAliveService.kt`（带引用计数，下载任务也可复用 `start(ctx, text)` / `stop(ctx)`）、`AndroidManifest.xml`、`app/build.gradle.kts`（新增 webkit 依赖）。
- **给另一个对话留的接缝**：
  - 附件：InputBar 左侧；`ChatMessage`（`data/Chat.kt`）加字段并同步 `toJson/fromJson`；`PromptBuilder.render` 决定每条消息怎么进提示词。
  - token 统计 / 压缩：`PromptBuilder.build` 里的预算循环 + `TokenEstimator`（`engine/Text.kt`，目前是保守估算，可替换成真实分词）；回复里的真实 token 数在 `GenStats`。
  - 工具调用：`StreamParser` 的停止符机制 + `ChatController.runGeneration`（可在一轮结束后解析工具调用并再发起一轮）。
  - 模型下载：参考 `ModelRepository.startImport`（后台协程 + 进度 StateFlow + 前台服务）。

## 4. 验证状态
已验证（沙箱内）：
- `StreamParser` 算法：Python 原型随机测试 7000+ 组合（回显 完整/尾部空白被裁/没有、任意分块、UTF-8/emoji 跨块、停止符、统计行）通过；Kotlin 是逐行移植。
- Java 辅助类（logcat 兜底、Preflight）：JDK + Android 桩编译零警告，自测 22 项通过。
- 新增纯逻辑（Vosk JSON/模型选择、TTS 声音选择、JS 转义/SQL 切分/表格、基准汇总/报告、朗读文本）的 Python 移植版用与 Kotlin 测试相同的期望值全部通过。
- `tools/verify_static.py`：XML 合法、括号配平、`app.mobilemoe.chat.*` import 都能解析、Compose 图标/Modifier import 齐全、清单与资源引用存在 → 0 错误 0 警告。

**未验证**：Kotlin/Compose 编译；Kotlin 单元测试；真机行为；性能与内存；语音（含 Vosk 反射、本机离线识别 API）；代码运行（含 SQL、async JS、Pyodide）；性能测试页；引用原文件夹；图标在各启动器上的实际显示。
已知的、可忽略的检查器警告：`PreflightAndroid.java` 里查询 `READ_EXTERNAL_STORAGE`（只用来解释失败原因，不需要声明）。

## 5. 真机验证清单
1. 安装 → 模型管理 → **运行自检**：期望“✅ 引擎可以在本机启动”，“运行前检查”无 ❌（CPU 要有 asimddp）。
2. 导入 S 模型 → 使用 → 发 `Who are you?`。
3. 菜单 → **查看运行日志**：确认“回显识别：true”、“命中停止符：<|eot|>”、有统计行；stdout 开头应是提示词。
4. 连续 3 轮以上对话：回复是否正常（检验推断的多轮模板）。不正常 → 把运行日志里的提示词贴出来对照模板。
5. 停止、重新生成、切到后台再回来（前台服务）。
6. 🎤 听写、朗读、语音对话模式。
7. JS 代码块“运行”；（CI 带了 Pyodide 的话）Python“运行”。
8. Android 11+：引用原文件夹。

## 6. 关键事实与来源
- runner（对 `llama_main` 的静态分析，见 `docs/runner/`）：NDK r28c，LOAD 段 16KB 对齐，只依赖 liblog/libm/libdl/libc；gflags：`--model_path --tokenizer_path --data_paths --prompt --prompt_file --temperature --seq_len --max_new_tokens --cpu_threads --warmup --num_bos --num_eos --ignore_eos --etdump_path`；内含 HF/Tekken/TikToken/SentencePiece/BPE 分词器、XNNPACK、torchao 低比特算子、MoE 算子；MoE 优化路径**断言 CPU 有 NEON 点积**（`cpuinfo_has_arm_neon_dot`）。
- 模型卡 `facebook/MobileMoE-*-PTE`：模型包 = `mobilemoe-{s,m,l}-pte/`（`model.pte`、`tokenizer.json`、`tokenizer_config.json`、`special_tokens_map.json`）；示例命令 `--tokenizer_path .`（文件夹）；单轮提示词格式见 README；**日志写 stderr，`PyTorchObserver` 统计行在 stdout**；Llama-3 词表，上下文 8192。
- 参考包 `mobilemoe-app-modules` / `mobilemoe-addons`：采用了 logcat 兜底（LogParser/LogcatReader/RunStats）、Preflight、回显尾部空白容错、超长输入截断、更多退出码提示。**没采用**它的默认模板 `LLAMA3_EOT`（`<|start_header_id|>…<|eot|>`）——与模型卡的 `<|header_start|>…<|eot|>` 不一致；也没采用“日志在 logcat”的判断（模型卡明确是 stderr）。

## 7. 新会话提示词（可直接粘贴）
> 我在做 MobileMoE 的安卓本地聊天 App，源码在附带的 zip（先读 HANDOFF.md 和 README.md）。它从未编译过。请先帮我修编译错误：我会贴 Gradle / GitHub Actions 的报错，你逐个修并说明改了哪个文件；不要重写整个模块，也不要改动 HANDOFF.md §3 列出的“给另一个对话留的接缝”。
