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
