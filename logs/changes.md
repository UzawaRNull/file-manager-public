# 变更记录

## CHG-20261223-01 · 2026-12-23 · 首次公开版源码整理

- 基线为 Initial change。以 1.0.0-rc3 建立独立源码仓库，保留应用、测试、构建工具和可再分发资源。应用功能和权限未变。
- 文件包括 `app/`、`test-apps/`、`scripts/`、`gradle/`、`gradlew`、`gradlew.bat`、`gradle.properties`、`settings.gradle`、`.gitattributes`、`.gitignore`、`README.md`、`LICENSE`、`THIRD_PARTY_NOTICES.md`、`docs/testing/README.md` 和本记录。
- 采用 GPL-3.0-only。保留第三方许可，整理字体许可文本的行尾空格。仓库检查兼容首次提交前的暂存区，忽略本地配置、构建输出和签名材料。
- 在 Windows 和 JDK 21 上离线运行 Standard。仓库检查、调试版、仪器测试包、分享接收器构建及 24 项 JVM 测试通过。Lint 共 0 个错误、106 条警告。
- P-03、P-05、REL-01、T-43 部分验证。Release 构建和包名、SDK、无联网权限检查通过。未配置正式签名，Release 流程在签名步骤受阻。未运行设备测试、真机安装和升级验证。

## CHG-20261224-07 · 2026-12-24 · 文件管理器 1.0.0-rc4 预发布版

- 基线为 581a56b475f214a2cfb3acfdf9234a6516482e39。更新 app/build.gradle、README.md 和 logs/changes.md，版本码从 5 升至 6，沿用原发布证书。
- app/src/main/ 下更新 Browser、BrowserMenu、Components、FileManagerApp、OperationsUi、UiController、Workspace 及 drawable-mdpi 中的 fm_filter.png、fm_type.png、fm_import.png。新增工作区导入入口和目录菜单粘贴，合并筛选面板，按场景显示文件定位，精简普通空状态。app/src/androidTest/ 下更新 V1UiDeviceTest 和 WorkspaceUiDeviceTest。
- 对应 FIND-03/04、COPY-01、NAV-06、STAGE-05、WS-02、UI-01、P-03、REL-01 和 T-07/14/16/18/25/28/30/35/42–45/49。JDK 21 离线构建、仓库检查和 24 项 JVM 测试通过，Lint 0 错误、105 条警告。Release 默认停在未签名步骤。单独签名后已核对 RC3 证书、APK 对齐、包名、版本、SDK 及无联网权限。签名 APK 的 SHA-256 为 165dd1c056bf2ca8fd7df7f0915fa6e2bff01359ac8548605db919d21886c984。
- 未在本次打包时重跑设备测试。真机安装、覆盖升级、数据保留、离线使用、下载监测、外置存储及跨应用兼容性尚待验收。

## CHG-20261224-13 · 2026-12-24 · FileDock 1.0.0-rc5 预发布版

- 基线 be3e14a5c696711326f01938edb4027fc28c6574。更新 app/build.gradle、README.md 和 logs/changes.md。版本码提升至 7，包名和权限不变。
- 应用更名为 FileDock。更新 app/src/main/ 下 AndroidManifest.xml、res/values/strings.xml、res/drawable/ic_app.xml、ic_launcher.xml、DeliveryDocumentsProvider、MonitorService、Browser 和 Settings。采用黄色文件夹和天空蓝停靠槽，放大桌面图案，保留应用内原尺寸。app/src/androidTest/ 下更新 NavDeviceTest 和 MonitorControlledDeviceTest。
- BRAND-01、SET-01、DL-05、SEND-03、P-03、REL-01，T-09、T-43、T-54。离线构建和 24 项 JVM 测试通过，Lint 0 错误、105 条警告。默认 Release 生成未签名包，随后使用原证书单独签名。v3 签名、文件对齐、包名、版本和无联网权限检查通过。APK SHA-256 为 bf7d53936591064b140b653a845e04c2db40e05795d8ec05deee5d0b368b3bc4。
- 专用模拟器隔离包从版本码 6 升至 7，工作区样本保留，标识测试和 4 项离线测试通过。真机安装、覆盖升级、数据保留、离线、下载监测、外置存储和跨应用兼容性仍待验收。

## CHG-20261226-01 · 2026-12-26 · FileDock 1.0.0-rc6 候选源码

- 基线 b8a750894794784a633cc896857c5de3d8942540。版本码 8，最低 API 31，目标 API 36。保留包名、权限和签名配置。待签名与发布。
- 精简浏览位置、首次引导、权限、工作区和无应用提示。区分页面与文件菜单，刷新使用共享索引，保留分组与滚动位置。工作区目录变更后同步路径，原生通知组保留可展开的操作行。
- 更新 app/build.gradle，应用中的 Browser、BrowserMenu、Components、FileManagerApp、Settings、Editor、OperationsUi、UiController、DiscoveryPages、PageRows、DeliveryCatalog、StageAlerts、IndexCoordinator、IndexScanner 和图标 fm_tasks_empty、fm_refresh。
- 测试涉及 SetupTest、DiscoveryTest、BackgroundTaskDeviceTest、EditorUiDeviceTest、NavDeviceTest、PresentationDeviceTest、StageAlertsDeviceTest、WorkspaceUiDeviceTest。同步 scripts/test/Test-Visual.ps1、docs/testing/README.md、README.md 和 logs/changes.md。
- REL-01、P-03、P-05、T-43、T-55 至 T-64。Release 离线检查中，仓库、构建、27 项 JVM、应用标识和无联网权限检查通过。未签名包通过 16 KiB 对齐检查，签名校验受阻，真机覆盖升级及数据保留未验收。

## CHG-20261226-03 · 2026-12-26 · FileDock 1.0.0-rc6 签名预发布

- 基线 3c7094333bf93cdf239ec0046a8ae07e7f0d9424。更新 README.md 和 logs/changes.md，保留本次构建的全部源码及配置。发布附件为 APK、SHA-256 和第三方声明。
- REL-01、P-03、P-05、T-43、T-54 至 T-64。仓库检查、构建和 27 项 JVM 测试通过，Lint 0 错误、105 警告和 1 提示。默认构建输出未签名，另用 RC5 证书签名。v3、16 KiB 对齐、包名、版本码 8、API 31/36 及权限检查通过，未声明联网权限。APK SHA-256 为 2d6248b1617195102d862225c743260dc94eff393a70b3afe7067bfd6b14138f。
- 专用模拟器隔离包从版本码 7 升至 8 后保留工作区样本，标识和离线用例通过。正式签名包的真机升级、数据保留、外置存储、下载监测和跨应用兼容性待验收。

## CHG-20261227-01 · 2026-12-27 · FileDock 1.0.0-rc7 预发布

- 基线 e4d5ecaa2348f8783ab89b68d3c90aa801187064。版本码 9，最低 API 31，目标 API 36。更新 app/build.gradle、AndroidManifest.xml、README.md、docs/testing/README.md、logs/changes.md。
- 用主卷 MediaStore 增量事件替换下载目录扫描。核实来源、发布状态、文件版本和应用写入，避免普通编辑和不确定事件误报。保留独立的最近文件发现。变更包括 BootReceiver、DeliveryCatalog、Discovery、DownloadEvents、IndexObservers、MonitorMedia、MonitorService、TaskService、Browser、FileManagerApp、MonitorSettings、Settings、UiController。
- 测试涉及 DownloadEventsTest、NavTabsTest、MonitorControlledDeviceTest、MonitorSettingsDeviceTest。REL-01、P-03、P-05、DL-01–08、PERM-01–03、T-09、T-20–22、T-43、T-65–70。仓库检查、构建和 35 项 JVM 测试通过，Lint 0 错误、96 警告和 1 提示。默认产物未签名，单独签名后 v3、与 RC6 同证书、16 KiB 对齐、身份和权限检查通过。APK SHA-256 为 b5a0e9e076f382fe7f9478ac4ca44a9faafa61cd1e26aa0db7de9cc4da881421。
- 专用模拟器隔离包由 8 升至 9，保留工作区样本、模式、筛选、历史和暂存引用，冷启动复查、8 项导航与监测测试及 4 项离线测试通过。覆盖安装可能清除旧通知，真机升级、数据保留和各来源下载时效尚未完成验证。

## CHG-20261227-02 · 2026-12-27 · FileDock 1.0.0-rc8 预发布

- 基线 1e7275a042236f40fdb254b0d6db9d15abac3a19。更新 app/build.gradle、README.md、docs/testing/README.md 和 logs/changes.md。版本码 10，最低 API 31，目标 API 36。
- Browser、BrowserMenu、FileManagerApp、NavTabs、Settings、TabStrip、UiController 实现选址侧栏、独立返回、末尾追加和拖动时实时让位。粘贴仅从目录菜单执行，支持跨标签重复粘贴，移除取消复制命令。增加和更新 NavTabsTest、NavDeviceTest、WorkspaceUiDeviceTest、PresentationDeviceTest 以及 scripts/test/Test-TabInteractions.ps1。
- REL-01、P-03、P-05、TAB-01–04、NAV-02、NAV-04、COPY-01，T-09、T-17、T-18、T-43、T-45、T-49、T-53、T-55、T-58、T-61。Release 构建和 36 项 JVM 测试通过，Lint 0 错误、96 警告、1 提示。优化包另行签名后通过 v3、RC7 同证书、16 KiB 对齐、身份及权限核对，未声明联网权限。APK SHA-256 为 6619f73b5d39209b0242ce1cd5797036455f16e2fdb07b2a708b3c4f1cd21323。
- 模拟器隔离包从 RC7 覆盖到 RC8，两次冷启动后工作区样本、标签顺序、显示偏好、搜索历史和两项暂存引用保留。首次回归受系统界面弹窗和空工作区前提影响。全新只读实例重新覆盖安装后，24 项导航、粘贴、工作区和引导回归及 4 项离线测试通过。升级可能清除旧通知，模拟器曾记录慢帧，真机升级及实际流畅度尚待验证。
