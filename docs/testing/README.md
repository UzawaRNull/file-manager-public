# 文件管理器测试指南

所有命令从仓库根目录运行。使用 PowerShell 7.2 以上、JDK 21、Android SDK 36、Build Tools 36.1.0 和项目 Gradle Wrapper。确认 JAVA_HOME 指向 JDK 21，ANDROID_HOME 指向 SDK。首次获取依赖需联网，已有缓存可以加 `-Offline`。这个参数仅限制 Gradle，模拟器网络切换仅在 Full 的离线用例中发生。

如果 PATH 中的 `java.exe` 是 JDK 21 而 JAVA_HOME 指向另一个版本，可在当前终端先核对再临时选择。不会修改系统配置。

```powershell
java -version
$env:JAVA_HOME = Split-Path (Split-Path (Get-Command java.exe).Source)
```

## 如何选择检查范围

| 级别 | 命令 | 适用范围 |
|---|---|---|
| 快速 | `./scripts/Invoke-Checks.ps1 -Level Quick` | 本次改动的仓库检查和 JVM 单元测试 |
| 标准 | `./scripts/Invoke-Checks.ps1 -Level Standard` | 快速检查、主应用与测试 APK 编译、独立接收器构建和两个模块的 Debug Lint |
| 设备 | `./scripts/Invoke-Checks.ps1 -Level Device -Serial emulator-5580` | 专用模拟器、隔离包构建与安装、全量仪器测试。不含 JVM 和 Lint |
| 完整自动化 | `./scripts/Invoke-Checks.ps1 -Level Full -Serial emulator-5580` | 标准检查使用隔离包，追加设备、Chrome 单选及多选、独立接收器和离线测试 |
| 发布 | `./scripts/Invoke-Checks.ps1 -Level Release` | 标准检查、正式包构建、身份、SDK、联网权限和签名校验。默认产物未签名，按预期返回非零状态 |

仅修改文档时可以独立运行 `./scripts/checks/Test-RepoHygiene.ps1`。它检查新增或变化的路径、可疑凭据及本机路径、修改过的 Markdown 文件中的相对链接、必需样本和 PowerShell 语法。它是启发式检查，不能保证发现所有敏感信息。提交前仍需审阅暂存差异。

## 专用模拟器

先用 `adb devices -l` 确认序列号。示例端口可变，专用 AVD 名为 `File_Manager_API_37`。建议用独立的临时只读实例测试，避免下次启动沿用样本或改变授权状态。禁止在个人设备和含真实资料的模拟器上执行设备流程。

```powershell
& "$env:ANDROID_HOME/emulator/emulator.exe" -avd File_Manager_API_37 -port 5580 -read-only -no-snapshot -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect
```

启动命令占用终端。另开终端等待完全启动后执行检查。Chrome 必须已安装，使用专用未登录配置。Full 使用 Python 3 在本机回环地址的 19897 端口提供静态测试页，通过 adb reverse 连接，结束时关闭本次服务并撤销映射。可通过 `-PythonPath` 指向 python.exe，通过 `-AdbPath` 指向 adb.exe。

- 入口只接受明确指定的专用模拟器。Device 和 Full 设置 `-PisolatedQa`，检查包名后安装 .qa 和 .qa.test，向 .qa 授予所有文件访问与通知权限。安装遇签名冲突立即停止，保留原包。预先存在的分享接收器也会阻止分享回归。
- 浏览器单选和多选分别生成独立的八位随机样本标识并立即读取样本。重复运行时，仅移除生成目录和文件名完全匹配的旧测试暂存引用，保留原件。分享测试通过临时独立 UID 读取 PDF 和 PNG。为便于复核，临时模拟器中会保留本轮样本，结束只读实例后丢弃本轮状态。离线测试记录并复核原有 Wi-Fi、移动数据和飞行模式。
- 全量仪器测试自动发现用例。单独重跑离线和浏览器测试时会再次运行有关方法，不能相加作为覆盖数量。

## UI 截图与手势回归

在 Windows 上先运行 Device 或 Full 并等待结束，使用同一临时专用实例与已安装的最新隔离包。执行时不能与其他设备测试并行。保持默认显示大小和密度，系统字号和动画设置由脚本记录并恢复。

```powershell
./scripts/test/Test-Visual.ps1 -Serial emulator-5580
./scripts/test/Test-Visual.ps1 -Serial emulator-5580 -Widths 360 -Fonts 1 -NoMotion
./scripts/test/Test-Visual.ps1 -Serial emulator-5580 -RunName rc8
```

指定新的 `-RunName` 可在 build/visual 下另建目录保存截图，保留以往的结果。

脚本运行 PresentationDeviceTest，覆盖实际目录、暂存引用、引导与权限、只读压缩包、标签、配置重建、选择和主题。测试文件位于本轮独立目录。默认宽度 360、393、412 dp，窗口高 800 dp，密度 320 dpi，字号 100% 和 130%。输出在 build/visual 下按宽度、字号和关闭动画开关分组，包含 visual.txt、应用窗口截图和 samples.json。只将本轮测试通过的截图用于比较。采样检查明暗背景、选择色块高度与禁用动画的终态，不能证明所有像素一致。

### 标签与粘贴回归

Device 完成后，在同一专用只读模拟器上执行 `./scripts/test/Test-TabInteractions.ps1 -Serial emulator-5580`，不与其他设备任务并行。默认检查 360、393、412 dp，字号 100% 与 130%，结束时恢复显示设置。各组结果见 `logs/build/checks/tabs-<运行编号>/<宽度>-<字号>/tests.txt`。检查 qa-tabs-motion.csv 中邻项在按住时的位移和抬手后的归位，配合明暗主题截图核对。测试帧时钟不代表真实帧率。360 dp 正常字号另验菜单粘贴、重复复制与引导。

### 受控滚动采样

在 Full 和 UI 检查结束后，使用同一专用临时只读实例执行 `./scripts/test/Test-ScrollProfile.ps1 -Serial emulator-5580`。脚本仅向 Download 下新建的随机目录写入 300 个文本样本，通过文件定位入口冷启动隔离包 3 次，执行 8 次滑动。输出在 build/visual/profile 下。start.txt 为冷启动时间，gfx.txt 为滚动区间帧统计，before.txt、mem.txt、after.txt 为滑动前、结束时和 8 秒后的内存快照，scrolled.png 用于核验实际页面。CPU 仅为系统统计窗口。结束临时只读实例后样本随实例丢弃。

### RC3 发现与进程恢复

先在专用只读模拟器上安装最新隔离包及测试包。独占该模拟器执行 `./scripts/test/Test-DiscoveryProfile.ps1 -Serial emulator-5580`。可传 `-Sizes 100,1000,10000` 或额外的 20000。脚本核对 AVD 和隔离包原有授权，临时撤销并还原该包的所有文件访问，使每档首次建库可独立复现。不会清空应用数据。输出位于 `logs/build/checks/discovery-<时间>/`。

每档两个独立测试进程共用 UUID 和标记文件。第一个进程写入 Download/FmProfile-<UUID>，一半文件在根下，另一半在 a/b/c/d/e/<组号> 下重用文件名。七种扩展名为 txt、jpg、mp4、pdf、mp3、apk、zip。正文是短测试字符串，测量范围仅涉及发现和列表，真实解码另由预览测试覆盖。重启进程核对标记、样本完整性及零全量扫描后清理本轮目录。若中断，保留现场供核验，随只读实例退出丢弃。

从 instrumentation 的 measurement 行读取结果。时间单位为毫秒。workspace 从启动 Activity 开始计，first 从主线程提交导航到控制器达到指定行数，首次打开和文档为至少一行，warm 和 switch 为达到样本规模。complete 另需页面退出加载。completeFromLaunch 还要求全部指定样本存在且索引完成。reopen20 记录 20 次关闭重开的调度与同步取值，另做 50 次三页轮换和两轮六分类。两次全量计数必须相等。通过外部文件路径创建和删除单个测试文件，记录更新延迟。dbQuery 仅计 SQLite 首批读取。cpu 为进程累计 CPU 毫秒，heap 为采样点 Java 堆已用字节，二者均不代表系统峰值。滚动帧和进程 PSS 另见滚动脚本。以上值不等同于屏幕绘制完成时间。

每个规模的 `*-index.txt` 按测试进程筛选调试日志。首次 full=1 的 elapsed 包括查询、遍历、写库、发布和注册监听。后续 full 值是累计次数，delta 为本轮变动的文件行数。reopen20 行末附带交互结束时的 pssKiB 和进程从启动至该时刻的峰值 peakRssKiB，后者包含样本创建。没有开启系统访问权限时，先完成 Full 的安装步骤。请勿用正式包或个人目录替代隔离夹具。

## 结果与验收

每次运行生成 `logs/build/checks/<运行编号>/summary.json` 和各阶段的本地输出，原始日志不纳入 Git。摘要记录 Git 版本、工作区状态、级别、耗时和阶段统计。PASS 为阶段成功，FAIL 表示失败，BLOCKED 表示缺少条件，NOT RUN 表示未执行。失败或签名受阻时返回非零，未执行阶段不得作为通过证据。只运行自动化时产品验收始终是 INCOMPLETE。

默认输出在系统临时目录下的 `fm-checks/standard/app` 或 `fm-checks/isolated/app`。可用 `-BuildDir` 指向专用 ASCII 绝对路径。JUnit XML 位于该目录下的 `test-results/testDebugUnitTest/`，Lint 位于 `reports/`。接收器产物和报告在 `test-apps/share-receiver/build/`。避免同时运行多个使用同一输出目录或设备的检查。

真实下载来源、跨应用接收、正式签名与升级兼容性需要单独验证。模拟器结果不能替代真机验证。

## 下载监测的隔离验证

RC7 起，下载提醒以系统媒体索引为发现来源。DownloadEventsTest 检查代次、重新授权、正式发布、来源冲突及重复事件。MonitorControlledDeviceTest 由独立写入方创建带随机标识的系统索引样本，核对未完成文件、同名定位、重新下载、过滤及停用。MonitorSettingsDeviceTest 从实际状态通知进入设置，验证模式、筛选、渠道、重置及主题。两项设备测试随隔离包的全量测试执行。

受控网络来源标志和浏览器传输样本只用于验证对应环节。实际应用下载应另记来源完成时间、检测时间和通知可见时间，单列漏报、误报和超时。覆盖升级时核对原有数据、授权、偏好、暂存引用和通知。不要为解决签名冲突卸载应用。
