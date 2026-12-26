# FileDock

简体中文的本地文件管理器，适用于 Android 12 及以上版本。使用 Kotlin、Jetpack Compose 和 Material 3 构建。

**[FileDock 1.0.0-rc8（版本码 10）](https://github.com/UzawaRNull/file-manager-public/releases/tag/v1.0.0-rc8) 为预发布版。** 支持 Android 12 及以上设备。升级前请先导出工作区、核实备份。系统在覆盖安装时可能清除已有下载通知。正式签名包的真机覆盖升级、数据保留和不同来源的下载提醒仍待验证。

RC8 中，点＋会在最右侧添加并选中新标签。长按拖动时相邻标签实时让位。选择位置页可打开侧栏，从手机存储返回时先回到选择位置，再回工作区。复制后请从目标目录的右上角菜单粘贴。可跨标签重复粘贴，下一次复制会替换待粘贴内容，已移除取消复制命令。

自 RC7 起，FileDock 使用 Android 系统媒体索引识别可访问的下载，移除了监测目录设置。文件达到稳定、可读且能够定位后才提醒。系统提供的信息不足时可能漏报，可在「最近文件」查找。实时模式显示静默状态通知，轻量模式可能延迟或遗漏提醒。通知类型筛选只影响提醒，不会隐藏最近文件。

## 常用场景

- **找回刚下载的文件**　从侧栏打开「最近文件」，按来源和时间浏览。通过文件菜单的「打开文件目录」定位原件。
- **跨目录整理**　在多个标签中浏览不同目录，复制或移动文件。支持搜索、分类、收藏和回收站。
- **发送多处的文件**　把文件加入暂存区，再通过分享或兼容的系统文件选择器交给其他应用。暂存区保存引用，删除原件后引用可能失效。
- **保存独立副本**　导入「工作区」会创建应用私有副本。卸载或清除应用数据前，请先用「全部导出」备份。

## 权限与数据

主应用未声明 `INTERNET` 权限。文件索引保存在本机。分享或交给其他应用打开后，接收应用可以按其自身规则处理文件。

可授予所有文件访问权限，或通过系统文件选择器仅授权指定文件夹。跳过授权后仍可使用工作区。下载监测只覆盖可访问的位置，后台运行和通知还会受到系统权限与省电策略限制。

## 从源码构建

准备 JDK 21、Android SDK Platform 36 和 Build Tools 36.1.0，配置 `JAVA_HOME` 与 `ANDROID_HOME`。使用仓库自带的 Gradle Wrapper，首次构建需联网获取依赖。以下命令在仓库根目录执行。

Windows PowerShell

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest
```

Linux 或 macOS

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest
```

默认调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。应用包名为 `dev.filemanager.downloadprobe`。已有同名应用时，先确认签名兼容性并备份数据。调试包与正式签名包不能直接互相覆盖。

在 Windows 上建议使用纯英文路径。若路径中的中文影响 JVM 测试，可用 `-PandroidBuildDir` 指定独立的 ASCII 绝对路径作为主应用输出目录。

## 验证与开发

在 Windows PowerShell 7.2 或更高版本运行以下命令，可以检查仓库、构建主应用和测试包、执行 Lint 与 JVM 测试。

```powershell
./scripts/Invoke-Checks.ps1 -Level Standard
```

运行设备测试前请阅读[测试指南](docs/testing/README.md)。设备脚本仅适用于专用模拟器和隔离测试包，请勿在个人手机上运行。`test-apps/share-receiver` 是用于验证跨应用分享的独立接收器。

`:app:assembleRelease` 默认生成未签名 APK。仓库不包含正式签名密钥。

## 许可

本项目的原创代码、文档、五张引导页插画和新增的筛选、类型、导入图标采用 [GNU GPL 第 3 版](LICENSE)（`GPL-3.0-only`）。本程序不提供任何担保，具体条款见许可证全文。

第三方字体、图标和构建工具保留原有许可，详见[第三方声明](THIRD_PARTY_NOTICES.md)。
