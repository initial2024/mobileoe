# MobileMoE Chat

在手机上**本地**运行 Meta MobileMoE（INT4 QAT 的 ExecuTorch `.pte`）的安卓聊天 App。Kotlin + Jetpack Compose。
推理引擎是你编译的 `llama_main`（ExecuTorch 修订版 `4776f71b`，arm64），随 APK 一起打包，作为子进程运行。App 声明 `INTERNET`，用于用户主动下载模型；推理和代码执行设计为本地运行，尚需真机验证。系统语音服务可能联网。

> **候选版状态（2026-12-07）**：Android 编译及软件检查已有 CI 记录，M 和 L 已有用户真机基线。各次真机表现见 [候选版验收矩阵](docs/CANDIDATE.md)。新版功能见 [验收清单](docs/TESTING.md) 和 [runner 构建说明](docs/runner/BUILD.md)。

## 功能

| 模块 | 内容 |
|---|---|
| 聊天 | 流式输出、停止、重新生成、Markdown 渲染（代码块/列表/标题/粗斜体/引用）、对话历史（抽屉：新建/切换/重命名/删除）、导出文本、每条回复的速度统计、生成时保持亮屏、等待时显示已用秒数 |
| 模型管理 | 官方 S/M/L 下载、暂停和续传、大小/完整性校验、设备内存推荐；复制导入（选文件夹 / 多选文件，带进度和取消）、**引用原文件夹（不复制，需“所有文件访问权限”，Android 11+）**、`adb push` 自动识别、删除、内存占比提示 |
| 运行前检查 | CPU 是否有 Arm NEON 点积（`asimddp`，runner 的 MoE 算子会断言它）、runner 可执行、模型/分词器文件是否有效（识别 HTML/Git-LFS 指针等假下载）、内存与存储 |
| 对话增强 | Token 用量与详细统计、自动/智能/快速压缩、摘要展开、文件及字幕文本提取、图片和 PDF 离线 OCR、本机时间查询、聊天计算与换算（默认关闭） |
| 设置 | 温度、最大生成长度、CPU 线程、上下文预算、系统提示词、聊天模板预设 + 自定义（带提示词预览）、`--num_bos`、额外命令行参数、速度统计开关、恢复默认 |
| 运行日志 | 菜单 → “查看运行日志”：完整命令行、退出码、回显是否识别、停止符、统计、提示词首尾、stdout 开头、stderr 末 80 行 |
| 语音 | 🎤 听写、每条回复“朗读”、**语音对话模式**（听 → 发送 → 生成 → 朗读 → 再听）。识别引擎：Vosk 离线模型（可选库）/ 本机离线识别（Android 12+，系统语言包）/ 系统识别，默认“自动”= 离线优先；朗读可限定只用离线声音（全部在 `voice/`） |
| 计算与代码 | 输入框「+ → 本机计算」直接求值，可复制结果或插入草稿。输入「写一段 Python 并运行」或 `/run python …` 可请求本机执行一段完成的 Python 计算代码，真实输出随会话保存。代码块手动运行支持 JavaScript、Python 和内存 SQLite |
| 附件快捷问题 | 读取完成后提供「提取数值」和「带出处摘要」，将问题填入草稿供确认后发送 |
| 回复语言 | 默认优先简体中文，尊重明确指定的回复或翻译语言。可在「设置 → 生成 → 回复语言」选择「模型默认」 |
| 本机时间 | 询问「现在几点」「今天几号」「明天星期几」「本地时区」直接读取手机时间，也可用 `/time Asia/Singapore` 查指定时区。可在消息上点「刷新」 |
| SSH 参数解析 | 粘贴基本 SSH 登录命令，手机离线读出用户名、主机和端口，可并排比较。处理的是命令文本 |
| 重复保护 | 普通回复生成时识别长文本重复和时间变化但活动反复的列表，自动停止并保留前段。需要生成重复模板时，可在生成设置中关闭 |
| 补充与重答 | 「具体的」「详细介绍」「再想想」「举个例子」等追问以原问题为主题，按追问要求补充细节。若模型复述近期同主题的答案，最多自动重试一次 |
| 防串话 | 单个英文词或人名默认开始话题，可点「续接上文」。其他问题可从菜单指定「下一条开始新话题」。旧消息仍可查看，当前推理只使用新话题及其后续 |
| Orbit 联动 | 从「打开 Orbit 邮件」进入 Orbit。支持双方正式签名的版本可在 Orbit 内请求 M 对所选普通邮件做临时摘要，也可为邮箱用途建议前缀。查看验证码、实际创建及删除由 Orbit 界面处理 |
| 性能测试 | 模型管理 → “性能测试”：快速 / 标准 / 线程扫描，测 prefill、decode、首字时间，取中位数，可复制/分享报告 |
| 稳定性 | 生成/导入期间前台服务保活；被杀、崩溃、缺 CPU 指令、上下文超限等都有明确提示 |

新对话首次完成普通回复后，由当前本地模型拟一个短标题。可在设置关闭，也可手动改名。

发送「你有什么工具可以使用？」或 `/tools` 可查看本机功能与设置状态，`/model` 显示当前选择的模型。「手机电量多少」「手机还剩多少空间」「手机还有多少内存」可直接读取系统数据。

发送 `/inspect battery`，或发送「用 Python 查一下手机电量」，会显示本机查询结果，并让本地模型生成一段 Python 读取这次查询的电量。可把 `battery` 换成 `memory`、`storage`、`device`、`model`、`tools` 或 `time`。代码通过 `read_local("字段名")` 读取本次范围内的只读数据。普通代码与聊天没有这个接口，查询不访问其他应用、私人文件或网络。

新对话的上下文条从 0% 开始。键入消息后显示预计输入用量，点击用量条可查看系统提示、附件及回复预留。MobileMoE PTE 模型的上下文上限为 8192 Tokens，提示词和回复共享窗口。

从输入框「+ → 添加文件」选择 TXT、Markdown、CSV、DOCX/XLSX/PPTX、PDF 或 SRT/VTT 等文件。图片和 PDF 通过设备端 OCR 提取文字，单个 PDF 最多识别前 15 页。点待发送的附件可分页预览提取文本，选择「只附加本段」可针对长文档中的某一段提问。

新对话可点击「运行本机 Python 示例」，也可发送 `/run python` 并在下一行输入代码。这条路径直接执行用户输入，可在未加载模型时使用。发送「写一段 Python 并运行」则由模型先生成一段代码，再由本机受限解释器执行。运行结果会标明成功、失败或拒绝。

## 下载 MobileMoE 模型

在聊天首页点「获取模型」，在模型页顶部选择 S、M 或 L。首次点「授权并下载」，在 Hugging Face 模型页接受许可，在同一账号创建有读取该模型权限的 Token，返回粘贴并确认。以后点击「一键下载」即可开始传输、校验和安装。不同模型的访问许可由各自模型页处理。

Token 默认只用于当前 App 进程。主动勾选「在本机加密记住」后，应用用 Android Keystore 保护加密密钥，可在「管理下载授权」中清除。官方模型固定使用 Hugging Face，公开镜像的请求不会携带账号 Token。

## 工作原理

```
输入 → ChatController ─ PromptBuilder（聊天模板 + 历史截断）─▶ RunnerEngine
                                          │  ProcessBuilder: libllama_main.so --model_path=… --tokenizer_path=<模型文件夹> --prompt_file=…
                                          ▼
   stdout: [回显的提示词][回复…][<|eot|>][PyTorchObserver {json}]          stderr: ExecuTorch 日志
                                          │
                                   StreamParser（去回显 / 在停止符处截断 / 取统计）
                                          ▼
                      ChatRepository（StateFlow）→ Compose UI（Markdown）→ 语音朗读 / 代码运行
```

1. **runner 当作 `libllama_main.so` 放进 `jniLibs/arm64-v8a/`**，`useLegacyPackaging = true`，安装时被解压到 `nativeLibraryDir`；Android 10+ 只允许从这里 `exec` 自带的可执行文件。若系统仍拒绝直接执行（`error=13`），会自动改用 `/system/bin/linker64 <runner> …` 启动（只需要映射文件的权限）；用了哪种方式会写在“运行日志”和自检结果里。
2. **一轮回复 = 一个进程。** 提示词写进每次运行独立的缓存文件，用 `--prompt_file` 传入。runner 没有会话/KV 缓存复用，所以每轮都会重新处理整段历史（历史越长首字越慢）；超出“上下文预算”时自动丢最早的消息，单条过长则截掉开头并加 `[...]`。
3. **聊天模板**：单轮格式取自模型卡 `facebook/MobileMoE-*-PTE`：
   `<|begin_of_text|><|header_start|>user<|header_end|>\n\n{msg}<|eot|><|header_start|>assistant<|header_end|>\n\n`。
   多轮和 system 轮按同样的 `header … eot` 规则**推断**（模型卡用 `apply_chat_template` 生成，Jinja 原文看不到）。可在 设置 → 聊天模板 里改。
4. **stdout 解析**：runner 会先把提示词原样回显，再逐 token 输出，EOS 的文本（`<|eot|>`）也会被打印，最后一行是 `PyTorchObserver {json}`。`StreamParser` 去掉回显（尾部空白可有可无）、在停止符处截断、丢掉开头空白，并从 JSON 里算出 prefill / decode 速度。算法用 Python 原型做过 7000+ 组随机分块测试（`tools/proto`）。
5. **兜底**：若 stdout 没有统计行或进程异常，会去 logcat 里找（`LogcatFallback`）。

## 构建

要求：Android Studio Ladybug（2024.2.1）或更新；AGP 8.7.3 / Kotlin 2.0.21 / Gradle 8.9 / compileSdk 35 / minSdk 26 / targetSdk 34 / 仅 arm64-v8a。

- **Android Studio**：Open → Sync → Run。
- **GitHub Actions**（不用电脑）：推到 GitHub，Actions → *Build APK* → Run workflow，按 [CI 指南](docs/CI.md) 下载带运行号的 debug APK。工作流会顺带下载 Pyodide（可选）。
- **命令行**：安装 JDK 17、Gradle 8.9、Android SDK 35。设置 `ANDROID_HOME` 后运行 `bash tools/ci/fetch_pyodide.sh v0.26.4`，再运行 `gradle :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`。执行 `python3 tools/check_candidate_apk.py app/build/outputs/apk/debug/app-debug.apk` 检查 APK 与原生库。
- **签名**：`keystore/mobilemoe-ci.jks`（密码 `mobilemoe`）是一把**一次性的调试用钥匙**，让每次 CI 构建签名一致，新 APK 可原地覆盖安装（对话不丢）。不要用它发布东西。

不带编译器也能跑的检查：
```
python3 tools/verify_static.py        # XML、括号配平、import 能解析、Compose 图标/Modifier 导入、清单引用
python3 tools/proto/test_stream_parser.py   # StreamParser 算法原型
sh tools/selftest/run.sh              # Java 辅助类（logcat 兜底、Preflight）+ Android 桩
```

## Python 运行时（可选，实验性）
代码块里 `python` 的“运行”按钮用 Pyodide（WebAssembly 版 CPython）。需要把核心文件放进 `app/src/main/assets/pyodide/`：
`pyodide.js pyodide.asm.js pyodide.asm.wasm python_stdlib.zip pyodide-lock.json`（来自 `https://cdn.jsdelivr.net/pyodide/v0.26.4/full/`）。
GitHub Actions 工作流已自动下载；本地构建时自己放。没放时点“运行”只会提示“未安装”，JavaScript 不受影响。代码 WebView 禁止网络加载，所以只能跑标准库（不能 `pip install`）。

## 离线语音
语音全部在 `voice/` 里，对外接口不变（`VoiceManager.listen / speak / startVoiceChat …`）。**识别引擎**（设置“自动”时按这个顺序挑第一个可用的）：

1. **Vosk 离线模型**（可选）：在 `app/build.gradle.kts` 加两行依赖（版本以 <https://alphacephei.com/vosk/> 为准）
   ```
   implementation("com.alphacephei:vosk-android:0.3.47")
   implementation("net.java.dev.jna:jna:5.13.0@aar")
   ```
   代码用反射调用它，所以**不加依赖也能编译**，只是这个引擎显示“库未加入”。再从 <https://alphacephei.com/vosk/models> 下载 small 模型（中文 `vosk-model-small-cn`、英文 `vosk-model-small-en-us`），解压到手机，在“离线语音”面板里点“导入 Vosk 模型文件夹”（选包含 `am/` 和 `conf/` 的那层或它的上一级）。
2. **本机离线识别**（Android 12+）：系统自带的设备上识别器，需要先装语言包；Android 13+ 面板里可以查看已装语言并请求下载。
3. **系统语音识别**：普通识别器，请求“优先离线”，没有离线包时可能联网。

**朗读**：系统 TTS。面板里“朗读只用离线声音”会只挑 `不需要联网` 的已安装声音；没有就提示去安装离线语音数据。

**界面**：设置 → 语音，可切换识别引擎、管理 Vosk 模型、限定离线朗读。
想换成别的本地模型（Whisper / sherpa-onnx）：实现 `SttEngine`（`voice/SttEngine.kt`），在 `VoiceManager.pickStt()` 里挂上。

## 代码运行
- **JavaScript**：一次性 WebView 沙箱；代码被包进 async 函数（可以 `await`），`console.log/info/warn/error` 被捕获；单个表达式会打印 `=> 值`；`alert/confirm/prompt` 被吞掉。
- **Python**：Pyodide（需要 `assets/pyodide/` 核心文件，见上节）；解释器常驻，变量跨次运行保留（`CodeRunner.reset("python")` 清空）；超时（20 秒）会重置解释器；加载失败会附带诊断信息（失败的资源、脚本错误）。
- **SQL**：进程内的内存 SQLite；`SELECT/WITH/PRAGMA/EXPLAIN/VALUES` 以表格输出，其他语句执行后报 OK；库在进程存活期间保留（`reset("sql")` 清空）。
- 所有运行串行执行，输出超过 20000 字符会截断；代码 WebView 禁止网络加载，并限制文件访问；尚需隔离测试。

## 性能测试
模型管理页 → “性能测试”。用当前模型和模板、`--ignore_eos=true`、temperature 0，对固定长度的英文填充提示词各跑 N 次（≥3 次时丢掉第 1 次，它在为页缓存付费），报告 prefill tok/s、decode tok/s、首字时间；“线程扫描”会在 2/3/4/6/8（不超过核数）个线程下各测一遍，帮你找到最快的线程数。逻辑在 `engine/Benchmark.kt`，界面在 `ui/BenchmarkScreen.kt`，入口靠 `ui/Nav.kt`（只在 `ModelsScreen` 加了一个按钮）。

## 图标与资源
桌面图标由聊天气泡前景、紫色背景和系统单色主题层组成。预览见 `docs/icon-512.png`。`tools/make_icons.py` 生成通知图标、小型界面图标和颜色、文字资源。

## 单元测试（Kotlin，写了但没在这里跑过）
`EngineTest`（流解析 / 模板 / 提示词）、`SpeechTextTest`、`VoiceLogicTest`（Vosk JSON、模型选择、TTS 声音选择）、`CodeRunnerLogicTest`（语言、JS 转义、SQL 切分、表格、截断）、`BenchmarkTest`（中位数、汇总、方案、报告）。
`python3 tools/proto/test_logic_ports.py` 是这些纯逻辑的 Python 逐行移植，用同样的期望值验过一遍，说明算法和测试里手算的值是一致的。

## 目录

```
app/src/main/java/app/mobilemoe/chat/
  MoEApp.kt  MainActivity.kt  ChatController.kt     进程级单例 / 入口 / 聊天逻辑
  engine/   RunnerEngine  StreamParser  PromptBuilder  Text(转义,估算)  PreflightCheck  LogcatFallback  Benchmark
            Preflight.java  PreflightAndroid.java  LogParser.java  LogcatReader.java  LogReader.java  RunStats.java
  data/     Chat(消息/对话)  Template(模板预设)  Settings  ChatRepository  ModelRepository  Formats
  service/  KeepAliveService（前台服务）
  voice/    VoiceManager  SpeechText  SttEngine(系统/本机离线/Vosk)  VoskSupport  TtsVoices  VoiceModelStore  VoicePrefs  VoiceModelsPanel
  exec/     CodeRunner（JS / Python / SQL）
  ui/       ChatScreen  ModelsScreen  SettingsScreen  BenchmarkScreen  Markdown  Components  Theme  Util  AppRoot  Nav
app/src/main/jniLibs/arm64-v8a/libllama_main.so     ← 你的 runner（SHA256 见 docs/runner/SHA256SUMS）
app/src/main/assets/                                 pyodide_runner.html、pyodide/（可选）、licenses/
tools/  verify_static.py  make_icons.py  diff_zip.py  proto/  selftest/   检查、生成与对比脚本
docs/   用户指南.md  runner/                          用户说明、runner 元数据
```

## 换 runner
把新编译的 `llama_main` 覆盖为 `app/src/main/jniLibs/arm64-v8a/libllama_main.so`（文件名不变）。runner 版本必须和 `.pte` 的导出版本匹配（日志里出现 “schema version” 就是不匹配）。

## 排障小工具
- **运行日志**：菜单 → “查看运行日志”：命令行、启动方式、退出码、提示词首尾、stdout 开头、stderr。
- **崩溃记录**：App 崩溃时会把堆栈存下来，下次打开后同一个入口里会先显示“上次运行时 App 崩溃了”（`CrashLog.kt`）。没有 adb 也能拿到报错。

## 已知限制
- 没有 KV 缓存复用（CLI runner 的限制）；想要真正的多轮会话需要改用 JNI / AAR 的 session API。
- runner 的 `safe_printf` 会丢掉“单字节且不可打印”的 token：个别生僻字 / emoji 可能缺字。
- 只有 temperature（0–1），没有 top-p / top-k / 重复惩罚。
- 模型以英文为主，中文效果有限。
- UI 文案写死为中文（未做 i18n）。

## 类似项目（只是对照思路，没有拷贝它们的代码）
Google AI Edge Gallery（官方端侧模型体验 App）· PocketPal AI · SmolChat-Android · ExecuTorch `LlamaDemo` ·
Termux / Syncthing-Fork（从 `nativeLibraryDir` 执行自带二进制的做法）· sherpa-onnx（离线语音识别/合成）· Pyodide / Chaquopy（在应用里运行 Python 的两种方式）。

## 许可
ExecuTorch：BSD（见 `app/src/main/assets/licenses/EXECUTORCH-LICENSE`）。MobileMoE 模型：FAIR Noncommercial Research License，仅限非商业研究用途。本项目代码随你处置。
