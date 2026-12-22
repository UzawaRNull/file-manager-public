# 变更记录

## CHG-20261223-01 · 2026-12-23 · 首次公开版源码整理

- 基线为 Initial change。以 1.0.0-rc3 建立独立源码仓库，保留应用、测试、构建工具和可再分发资源。应用功能和权限未变。
- 文件包括 `app/`、`test-apps/`、`scripts/`、`gradle/`、`gradlew`、`gradlew.bat`、`gradle.properties`、`settings.gradle`、`.gitattributes`、`.gitignore`、`README.md`、`LICENSE`、`THIRD_PARTY_NOTICES.md`、`docs/testing/README.md` 和本记录。
- 采用 GPL-3.0-only。保留第三方许可，整理字体许可文本的行尾空格。仓库检查兼容首次提交前的暂存区，忽略本地配置、构建输出和签名材料。
- 在 Windows 和 JDK 21 上离线运行 Standard。仓库检查、调试版、仪器测试包、分享接收器构建及 24 项 JVM 测试通过。Lint 共 0 个错误、106 条警告。
- P-03、P-05、REL-01、T-43 部分验证。Release 构建和包名、SDK、无联网权限检查通过。未配置正式签名，Release 流程在签名步骤受阻。未运行设备测试、真机安装和升级验证。
