# CI 与发布：手机上怎么触发、怎么下载

工作流在 `.github/workflows/`，辅助脚本在 `tools/ci/`。候选 APK 通过 PR 的 Build APK 工作流获取。正式发版使用已经配置的永久签名。

## 0. 先说结论

| 工作流 | 什么时候跑 | 产出 | 去哪下载 |
|---|---|---|---|
| **Build APK**（`build-apk.yml`） | push 到 `main` / `master`；对它们的 PR；手动 Run workflow | debug APK：`MobileMoEChat-debug-run<运行号>-<提交号>.apk` | 那次运行页面**最底部的 Artifacts**（直接就是 APK，不用解压） |
| **Release**（`release.yml`） | 手动 Run workflow；明确选择 tag 后启用 publish 才公开发行 | 签名的 release APK + `.sha256` | 仓库的 **Releases** 页 → Assets |

- 只改了 `*.md` 或 `docs/` 的提交**不会**触发 Build APK（用不着编译）；手动 Run workflow 不受这个限制。
- 同一个分支上新的运行会取消还没跑完的旧运行。
- Build APK 有两个并行的作业：**静态检查**（几秒）和**构建 debug APK**。静态检查红了不会拦住 APK，但这次运行会带红色 ✗——点进去看哪一项没过。

## 1. 手机上怎么触发

### 1.1 自动：提交就行
在 GitHub 网页（或 App）里编辑文件并提交到 `main`，Build APK 自动开跑。

### 1.2 手动：Run workflow
1. 打开仓库 → **Actions** → 选 **Build APK**。
2. 点 **Run workflow** → 选分支 → （可选）改参数 → 再点绿色的 **Run workflow**。
   - `with_pyodide`：是否打包 Pyodide（让 Python 代码块能运行，APK 会变大）。默认勾选。
- GitHub Mobile App 自 2024-07 起也能手动运行：仓库 → Actions → Workflows → 选工作流 → Run workflow。
- 看不到 **Run workflow**？① 手机浏览器里切到“桌面版网站”；② 工作流文件必须已经在**默认分支**上，按钮才会出现；③ 需要仓库写权限；④ fork 来的仓库 Actions 默认是关的，要先在 Actions 页点启用。

### 1.3 永久签名试跑与正式发布

等待工作流位于默认分支。在 **Actions → Release → Run workflow** 选择对应分支，保持 `publish` 关闭。工作流生成签名试跑产物并报告证书 SHA-256。正式版还需完成真机验收和发行授权。选用经验证的版本 tag，在同一工作流手动启用 `publish`。创建 tag 自身不会公开发布。


## 2. 手机上怎么下载、安装

### 2.1 测试版（debug）
1. Actions → 点最新一次 **Build APK** 运行；顶部 Summary 里有 ✅ 和 APK 信息表。
2. 滚到页面**最底部的 Artifacts** → 点 `MobileMoEChat-debug-run42-a1b2c3d.apk`（42 = 运行号，`a1b2c3d` = 提交号）。需要登录 GitHub；artifact 保留 7 天。
3. 下载完点开 APK。第一次会要求允许浏览器 / 文件管理器“安装未知应用”，允许后安装；浏览器提示“此类文件可能损害设备”时选保留（所有 APK 都会这样提示）。具体菜单名随手机系统而异。
4. **覆盖安装**：同一把钥匙签的 APK 直接覆盖，聊天记录和已导入的模型都在。提示“与已有软件包冲突 / 应用未安装”＝签名不同，只能先卸载再装，而**卸载会清空对话和复制导入的模型**（它们在应用私有目录里；“引用原文件夹”的模型不受影响）。

### 2.2 正式版（Release）
仓库 → **Releases** → 最新那条 → **Assets** → 点 `MobileMoEChat-v1.0.0.apk`（旁边有 `.sha256`）。Release 附件不用解压，也没有保留期限。

## 3. 失败了怎么办
打开失败的那次运行，**不用下载任何东西**就能看到：
1. 页面顶部 **Summary** 里红色的 `❌ 构建失败` 块：编译错误（Kotlin / Java / 资源）和 Gradle 的 “What went wrong”，文件路径已去掉 runner 的长前缀。**长按选中 → 复制 → 整块贴给 AI 会话**（HANDOFF 里说的“把报错贴给新会话”就是这个）。
2. 页面上方的 **Annotations**：前 10 个编译错误直接标着 `文件:行号`。
3. 需要完整日志时：Artifacts 里的 `MobileMoEChat-reports-run<运行号>`（zip）：`build.log`、`unit-tests.log`、`app/build/reports/`（Gradle 自己的报告）、`app/build/test-results/`。
4. 没能识别出具体错误时，摘要里会给出日志的最后 40 行。

| 现象 | 多半是 | 怎么办 |
|---|---|---|
| 摘要里一串 `Unresolved reference` / `Type mismatch` | 代码没编过（项目从没编译过，预期会有） | 复制摘要给 AI 会话修 |
| `Could not resolve …` / `Could not GET …` | 下载依赖时网络抖动 | 运行页右上角 **Re-run jobs** |
| `licences have not been accepted` / `SDK location not found` | Android SDK 没准备好 | 贴给 AI 会话，看 `setup-android` 那一步 |
| `lintVitalRelease` 失败（只会出现在 Release） | 发布构建里的 lint 检查 | 见 §8.1 的 `lint { checkReleaseBuilds = false }` |
| 只有“静态检查”是红的，APK 正常 | `verify_static` / 自测 / 工作流检查没过 | 点进该作业，摘要表里哪项 ❌，下面有末尾 40 行 |
| 单元测试失败 | 测试没过 | **不影响 APK**；摘要里有失败用例的表格 |
| Release：“发布钥匙的 Secrets 只配了一部分” | 三个 Secrets 没配齐 | 配齐，或全删（§5） |
| 发布那一步报 403 / `Resource not accessible by integration` | 令牌没有写权限（工作流里已经申请了 `contents: write`，组织策略可能压低了） | 仓库 Settings → Actions → General → Workflow permissions 选 Read and write |
| 没有自动运行 | 只改了 `*.md` / `docs/`，或 fork 仓库没启用 Actions | 手动 Run workflow |

## 4. 工作流做了什么

**Build APK / 静态检查**：`tools/verify_static.py`、`tools/proto/test_stream_parser.py`、`tools/selftest/run.sh`（Java 辅助类）、`tools/ci/selftest.py`（CI 脚本自测）、`tools/ci/check_workflows.py`（工作流离线检查，需要 PyYAML，没有就自动跳过）。每项单独出结果，一项失败不会跳过其余几项。

**Build APK / 构建**：取代码（全部历史）→ JDK 17 → Android SDK → Gradle 8.9（带缓存）→ Pyodide（带缓存，下载失败只警告）→ `assembleDebug` → 把 APK 改名成带运行号 + 提交号的文件名 → 摘要（大小、SHA-256、包名/版本、权限、是否带 runner 和 Pyodide、签名证书）→ 上传 → Kotlin 单元测试与 lint（失败会使该次 CI 失败）→ 测试摘要 → 失败时上传报告。

**Release**：取代码（全部历史）→ JDK / SDK / Gradle / Pyodide（同上）→ 解析 tag、versionName、versionCode → `assembleRelease` → 用 `apksigner` 重新签名并校验 → 摘要 → 上传 artifact（试跑时这是唯一产出）→ 生成说明 → 发布到 Releases（已有同名 Release 就只上传附件，`--clobber`）。

`assembleRelease` 生成未签名文件。发行工作流只在签名步骤读取配置，并校验发布证书与公开 CI 测试证书不同。

## 5. 签名钥匙

### 5.1 现状
仓库里的 `keystore/mobilemoe-ci.jks`（口令和别名都是 `mobilemoe`）是公开的一次性钥匙，仅 debug 构建默认使用它。
- 好处：同一把钥匙 → 新 APK 直接覆盖安装，对话不丢。
- 坏处：谁都能用这把钥匙签出“同一个签名”的 APK。**只适合自用**（README 也说过不要用它发布东西）。因此 CI 测试钥匙不能用于公开 Release。

### 5.2 要对外发布时：配一把自己的钥匙
**换钥匙＝签名变＝用户必须先卸载再装（对话和复制导入的模型都会丢）**——自己的手机也一样。所以钥匙只生成一次；把 `.jks` 文件和口令备份到安全的地方（丢了就再也没法给已安装的人发更新）。

用电脑生成（装有 JDK 即可，命令我在沙箱里跑通了）：
```
keytool -genkeypair -v -keystore release.jks -storetype PKCS12 -alias mobilemoe-release -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=MobileMoE Chat"
```
按提示设口令。**keytool 默认生成 PKCS12，它的密钥口令必须和库口令相同**（另设的 `-keypass` 会被忽略并给出警告），所以只设一个口令、`RELEASE_KEY_PASSWORD` 留空。再转成一行 base64：
- Linux / Termux：`base64 -w0 release.jks`
- macOS：`base64 -i release.jks | tr -d '\n'`
- Windows PowerShell：`[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks"))`

（手机上没有电脑：Termux 里 `pkg install openjdk-17` 后同样能跑 keytool——这条我没验证。）

仓库 → **Settings → Secrets and variables → Actions → New repository secret**，建这几个：

| Secret | 内容 |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | 上面那串 base64（里面的换行、空格会被忽略） |
| `RELEASE_KEYSTORE_PASSWORD` | 库口令 |
| `RELEASE_KEY_ALIAS` | 上面的 `-alias`，即 `mobilemoe-release`（区分大小写） |
| `RELEASE_KEY_PASSWORD` | 可选；PKCS12 留空 |

- 三个必填的只配一部分，发布会直接报错，**不会**悄悄改用 CI 钥匙。
- 建议再在 **Variables** 标签页加变量 `REQUIRE_RELEASE_KEY` = `true`：以后哪怕 Secrets 被误删，发布也会失败，而不是悄悄改回 CI 钥匙（那会让所有人被迫卸载重装）。
- Secrets 只在 Release 工作流的“签名”这一步里可见；口令走环境变量，不出现在命令行或日志里；解码出来的钥匙文件用完即删。

### 5.3 怎么确认用的是哪把钥匙
运行摘要的 APK 信息表里有“签名钥匙”一行（与 CI 钥匙相同 / 不同），Release 说明里也写了证书 SHA-256。

## 6. 缓存、保留期、额度
- **Gradle**：`gradle/actions/setup-gradle@v6`，`cache-provider: basic`（开源的基础缓存；默认的 enhanced 缓存是带专有条款的组件，这里用不着）。只有默认分支上的运行会写缓存，其他分支 / PR / tag 只读。
- **Pyodide**：`actions/cache`，键 `pyodide-<版本>`。下载不全就不会被缓存（脚本会清掉残缺目录）。
- GitHub 的缓存规则：7 天没被用到会被清，每个仓库总量上限 10 GB。
- **Artifact 保留 7 天**（工作流里的 `retention-days: 7`）。私有仓库在免费计划里，artifact 和 Packages 共用约 500 MB（以 GitHub 当前的计费页为准）；debug APK 带 runner 和 Pyodide，大概几十 MB（没实测），攒多了上传会失败——到 Actions 页手动删旧的，或者把要留的放进 Release（Release 附件只限制单个文件 < 2 GiB，不占这个额度）。
- **分钟数**：免费计划的私有仓库每月 2000 分钟（Linux 按 1 倍）；公开仓库的标准 runner 免费。已采取的节省措施：只改 md / docs 不触发；同一分支的新运行取消旧运行；作业有超时（静态 10 分钟、构建 45、发布 60）。

## 7. 配置项一览
| 在哪 | 名称 | 作用 |
|---|---|---|
| Build APK 的 Run workflow | `with_pyodide` / `run_tests` | 见 §1.2 |
| Release 的 Run workflow | `publish` | 勾上并且“Use workflow from”是 tag 才会发布，否则试跑 |
| Secrets | `RELEASE_KEYSTORE_BASE64` / `RELEASE_KEYSTORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD` | 发布钥匙，见 §5 |
| Variables | `REQUIRE_RELEASE_KEY` | `true` ＝ 没有发布钥匙就拒绝发布 |
| 两个 yml 顶部的 `env:` | `GRADLE_VERSION`、`PYODIDE_VERSION` | 改的时候两个文件一起改（后者还要和 `app/src/main/assets/pyodide/README.txt` 一致） |

## 8. 给“合并窗口”的建议（我没有改这些文件）

### 8.1 `app/build.gradle.kts`
工作流已经在传 `-Pmoe.versionCode=<提交数>`（Release 还传 `-Pmoe.versionName=<tag 去掉 v>`），但文件里写死了 `versionCode = 1` / `versionName = "1.0.0"`，所以现在 **APK 里的版本号和 tag 对不上**（运行摘要里会有 ⚠ 提示）。要让它们生效，把 `defaultConfig` 里这两行换成：
```kotlin
        // CI passes -Pmoe.versionCode (commit count) and, for tags, -Pmoe.versionName; local builds keep the defaults.
        versionCode = (project.findProperty("moe.versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("moe.versionName") as String?) ?: "1.0.0"
```
用提交数当 versionCode，是为了后出的构建总能覆盖安装先出的（debug 和 release 用同一套规则，不会出现“装了 release 就装不回 debug”）。

可选：`android { }` 里加一段，避免 `assembleRelease` 里的 `lintVitalRelease` 成为发布失败的原因：
```kotlin
    lint {
        checkReleaseBuilds = false
    }
```
可选：把 release 那段的注释改成“Release 工作流会用 Secrets 里的发布钥匙重新签名，见 docs/CI.md §5”，现在的注释说“发布前换成自己的 signingConfig”，会误导。

以上都没编译过（AGP 8.7.3 + Kotlin DSL 的写法，我没法验证）。**不改也行**：工作流在这两处都能照常工作，只是版本号不会跟 tag 走。

### 8.2 `README.md`、`HANDOFF.md`、`docs/用户指南.md`
这几处还写着旧的下载方式（`app-debug.apk`）：
- `README.md` 第 48 行（“GitHub Actions（不用电脑）…下载 artifact 里的 `app-debug.apk`”）、`HANDOFF.md` 第 10 行、`docs/用户指南.md` 第 9 行。建议改成：*在 Actions → Build APK 的运行页面最底部点 `MobileMoEChat-debug-run<运行号>-<提交号>.apk` 下载（直接是 APK）；正式版见 Releases；详见 `docs/CI.md`*。
- `HANDOFF.md` 的文件清单里补上 `.github/workflows/*`、`tools/ci/*`、`docs/CI.md`，并记一笔：**原来的 `build-apk.yml` 有 2 处 YAML 语法错误**（两个 `name:` 里含 `: `），GitHub 会直接拒绝加载，所以它其实从没跑起来过——现已重写。
- 可选：`.gitignore` 加 `ci-out/` 和 `ci-cache/`（只有在本地跑 CI 脚本时才会生成）。

## 9. 没验证的东西（先读这个再信我）
**整体**：沙箱不能联网，工作流从未在 GitHub 上跑过。我做过的是离线检查：YAML 语法、每个 `run:` 块的 `bash -n`、`steps.*` / `inputs.*` 引用检查，以及用桩脚本（假的 `apksigner`、`aapt2`、`gh`）把工作流里的 `run:` 脚本真正执行了一遍（解析 tag、签名、发布、各种摘要、静态检查执行器），并故意改坏 29 处确认测试抓得到（最初有 2 处漏网，已补用例后重测）。这些都在 `tools/ci/selftest.py` 里，CI 的静态检查作业每次都会重跑。

**没法验证的**：
1. `actions/upload-artifact@v7` 的 `archive: false`（直接上传 APK）与 `overwrite: true` 一起用：官方说明里分别介绍过，没见过一起用的例子。万一直传失败，会自动退回上传 zip 的备用步骤。
2. `setup-gradle@v6` 的 `cache-provider: basic` 配合 `gradle-version: "8.9"`：输入名是查官方文档核对的，没实跑。
3. `apksigner` / `aapt2` 的输出格式（`certificate SHA-256 digest`、`dump badging`）按官方文档和公开示例写，没用真工具跑。解析不出来只会让摘要里对应的行显示“没能读出”，**签名是否成功只看 apksigner 的退出码**。
4. Kotlin / Gradle 错误日志的格式按 Kotlin 2.0 / Gradle 8.9 的常见输出写，没用真实日志验证；认不出时退化成“日志最后 40 行”。
5. 假设 `assembleRelease` 在 `lintVitalRelease` 上不会失败（见 §8.1）。
6. “在 Releases 页面建 tag 会触发 `push` tag 事件”（见 §1.3，有手动备用办法）。
7. runner 上有没有 PyYAML 没核对；没有的话“工作流文件检查”和自测里相关用例会自动跳过（仍显示通过）。
8. GitHub 界面上的按钮 / 菜单文案可能随版本变化；GitHub Mobile App 能不能直接下载 artifact 没验证，所以文档都写“用手机浏览器”。
9. §5.2 里 Termux 的做法；私有仓库额度的具体数字。
10. 版本号规则（提交数当 versionCode）要等 §8.1 的补丁被采用才生效。

**为了稳，我做的选择**（改了就要知道）：
- runner 固定成 `ubuntu-24.04`：`ubuntu-latest` 在 2026-10 到 11 之间已经切到 26.04，镜像里的软件可能不一样。想跟着最新就把两个 yml 里的 `runs-on` 改回 `ubuntu-latest`。
- 动作升到支持 Node 24 的主版本（checkout v6、setup-java v5、setup-android v4、setup-gradle v6、cache v5、upload-artifact v7）：GitHub 已在 2026-09 不再提供 Node 20，旧的 v4 动作可能出问题。以后升级主版本时改这几个数字即可；也可以加 Dependabot（`package-ecosystem: github-actions`）自动提 PR。
- 未配置发布钥匙时，公开 Release 会失败；非发布试跑仍可用 CI 测试钥匙。

## 10. 本地（沙箱里）能跑的检查
```
python3 tools/verify_static.py
python3 tools/proto/test_stream_parser.py
sh tools/selftest/run.sh
python3 tools/ci/selftest.py          # CI 脚本 + 工作流里 run: 脚本的自测（桩 apksigner / aapt2 / gh）
python3 tools/ci/check_workflows.py   # 工作流离线检查（需要 PyYAML 和 bash）
```
改了 `.github/workflows/*.yml` 之后务必先跑最后两条：原来的 `build-apk.yml` 就是因为一个没加引号的 `: ` 整个失效的。

| 文件 | 作用 |
|---|---|
| `tools/ci/ci_report.py` | 把编译错误 / 测试结果 / APK 信息 / 发布说明写成 markdown（只描述，从不决定构建成败） |
| `tools/ci/sign_apk.py` | 重新签名并校验；选钥匙、检查 Secrets 是否配齐 |
| `tools/ci/fetch_pyodide.sh` | 下载并放好 Pyodide（失败只警告） |
| `tools/ci/check_workflows.py` | 工作流离线检查 |
| `tools/ci/selftest.py` | 以上所有的自测 |
| `tools/ci/ci_common.py` | 共用的小函数 |
