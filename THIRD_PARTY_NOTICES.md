# 第三方声明

## 随源码提供的资源

| 组件 | 仓库中的文件 | 来源与许可 |
| --- | --- | --- |
| Material Icons Round | `app/src/main/res/font/material_icons_round.otf` | Copyright 2019 Google LLC. All Rights Reserved. [Material Design Icons](https://github.com/google/material-design-icons)，[Apache-2.0](app/src/main/assets/licenses/material_icons.txt) |
| Material Symbols Rounded | `app/src/main/res/drawable/fm_*.xml` | [Google Material Symbols](https://github.com/google/material-design-icons)，[Apache-2.0](app/src/main/assets/licenses/material_icons.txt)。图形已转换为 Android 矢量资源并调整居中位置。 |
| Noto Sans SC | `app/src/main/res/font/noto_sans_sc.ttf` | Copyright 2014-2021 Adobe，保留字体名称 Source。[SIL Open Font License 1.1](app/src/main/assets/licenses/noto_sans_sc.txt) |
| Gradle Wrapper | `gradlew`、`gradlew.bat`、`gradle/wrapper/` | [Gradle 8.13](https://github.com/gradle/gradle/tree/v8.13.0)，[Apache-2.0](app/src/main/assets/licenses/material_icons.txt)。启动脚本保留上游声明。 |

## 构建时获取的依赖

主应用使用 AndroidX、Jetpack Compose、Kotlin 协程和 [libarchive-android](https://github.com/zhanghai/libarchive-android)。测试使用 JUnit、AndroidX Test 和 Espresso。直接依赖及版本见[应用构建配置](app/build.gradle)和[测试接收器配置](test-apps/share-receiver/build.gradle)。

上述依赖由 Gradle 获取。分发编译产物前还需根据实际打包的依赖及原生库核对各自的版权、许可和通知要求。
