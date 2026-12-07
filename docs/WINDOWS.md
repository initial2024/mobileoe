# 多窗口任务提示词

每个窗口开头先粘“共用背景”，再粘该窗口自己的任务，并附上对应的 zip。

## 共用背景

```
【项目】MobileMoE Chat：Android 离线聊天应用，Kotlin + Jetpack Compose(Material3)，通过子进程运行 ExecuTorch 的 llama_main(arm64) 来跑 Meta 的 MobileMoE 模型。我会附上项目压缩包，请先读其中的 HANDOFF.md、README.md、TASKS.md。
【环境】沙箱没有 Android SDK、Gradle、Kotlin 编译器，也不能联网，代码从未编译过。可用的检查只有 tools/verify_static.py、tools/verify_compile_risks.py（如果有）和 JDK 的 javac（只能编 Java）。所以：改动小而稳，写完自己逐行复查，没把握的 API 不要用，拿不准的地方在报告里标"未验证"。
【协作】多个对话同时改同一个项目，只能改你名下的文件。
【交付】只交付你新增或修改的文件，打成 zip（保持相对路径），再附 CHANGES.md（逐个文件写改了什么、为什么、哪些没验证）。回复只说结论，别贴大段代码。
```

## 收尾窗口 A：把界面接完（优先）

附 `MobileMoEChat-merge-wip.zip`。名下文件：`ui/ChatExtras.kt`、`ui/DownloadSection.kt`、`ui/FeatureSettings.kt`（新建），以及 `ui/ChatScreen.kt`、`ui/ModelsScreen.kt`、`ui/SettingsScreen.kt` 里的“插一行”改动。**不要碰 `README.md`、`HANDOFF.md`、`docs/**`，那些归窗口 B。**

```
任务：按 docs/UI_INTEGRATION_TODO.md 把界面接完。后端（tokens / tools / attach / download 四个 Java 包，以及 ChatController、ContextHelper、AttachmentManager、OcrPlugin、ModelDownloader）已经写好，不要重写，只写界面。完成后运行 python3 tools/verify_static.py 和 sh tools/selftest/run-features.sh（需要 javac），再把 ChatController、ChatScreen、Chat.kt、PromptBuilder、ContextHelper、AttachmentManager、OcrPlugin、ModelDownloader 这几个我写的文件当编译器逐行审查一遍，发现问题直接改并写进 CHANGES.md。
```

## 合并窗口 B：叠加另外三个窗口的产物

附 `MobileMoEChat-merge-wip.zip` 加 `everything-you-sent.zip` 里的 W2 / W3 / W5 压缩包。

```
任务：把三个窗口的产物叠到合并包上。
1) W2（编译审查，MobileMoEChat_W2.zip）：KeepAliveService.kt 与 tools/verify_compile_risks.py 直接覆盖；CodeRunner.kt 不要整文件覆盖（合并包里的版本更新，且已经加了 blockNetworkLoads 和 try/catch），只确认 W2 的 run() 保护已经存在。另外按它的建议在 app/build.gradle.kts 显式加 material-icons-core，并给 ChatScreen.InputBar 加 @OptIn(ExperimentalMaterial3Api::class)。
2) W3（CI 与发布，W3-CI-Release.zip）：覆盖 .github/**、docs/CI.md、tools/ci/**；按它的 docs/CI.md §8.1 修改 app/build.gradle.kts 里 versionCode / versionName 读取 moe.versionCode / moe.versionName；把 sh tools/selftest/run-features.sh 加进静态检查任务；README / HANDOFF / 用户指南里的 app-debug.apk 改成新文件名并指向 docs/CI.md。
3) 文档里关于网络权限的说法：应用现在有 INTERNET 权限，只用于下载模型，对话和代码不联网。把 README.md、HANDOFF.md、docs/用户指南.md 里“没有网络权限”的说法统一改掉。
4) W5（文档，1_MobileMoEChat_W5_docs.zip）：docs/FAQ.md、docs/TESTING.md、docs/架构说明.md、docs/用户指南.md 覆盖；然后在 TESTING.md 里补上新功能（上下文用量条、压缩、附件、下载、工具调用）的验收条目。
合并后跑 verify_static.py、verify_compile_risks.py、W3 的 tools/ci 自测，列出冲突和你的处理。
```

## 其余窗口（可并行）

- **W1 静态检查器升级**：名下 `tools/verify_static.py`、`tools/test_verify_static.py`。加：命名参数与参数个数检查、`when` 穷尽性、未知成员访问、缺 `@Composable`、Kotlin 2.0 常见陷阱；当前项目零误报，附测试。
- **W4 基准测试页**：chat A 已经做了（`ui/BenchmarkScreen.kt`、`engine/Benchmark.kt`），不用再开。
- **W6 单元测试**：名下 `app/src/test/**`。为 `StreamParser`、`Utf8Chunker`、模板预设、`PromptBuilder`（新签名：多了 `summary`、`extraSystem` 两个带默认值的参数）、`ContextHelper`、`Esc`、`formatBytes` 写 JUnit 测试。
- **W7 代码运行器加固**：chat A 已经做了，除非真机验收发现问题，否则不用再开。

## Phase 2（等编译和真机验收通过之后）

- **W8 消息操作与搜索**：编辑、删除、分支、置顶、会话搜索、导入导出。会改 `ChatScreen` 和 `ChatController`。
- **W9 国际化**：界面文字抽到 `strings.xml`（中 / 英）。会碰所有界面文件，单独最后做。
- **W10 CI 报错修复循环**：你把 Actions 的报错日志贴给它，按文件修，直到 APK 编译通过，再跑 `docs/TESTING.md` 的验收清单。
