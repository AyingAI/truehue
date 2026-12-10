# 本色相机 · TrueHue

TrueHue 是一款开源 Android 相机，适合拍夜街、室内暖灯和远处的细节。它在手机上处理照片，尽量保留现场光的冷暖和暗部层次。按下快门，就能得到可直接分享的照片。

**Android 12 及以上 · 小米 17 三枚后置镜头实测**

[获取与安装](#获取与安装) · [功能与手感](#功能与手感) · [设备支持](#设备支持) · [v0.9.1 更新说明](CHANGELOG.md)

![本色相机 TrueHue 封面插画，手机取景中是雨后街巷和暖色灯光](assets/truehue-cover.webp)

## 功能与手感

- **夜街、逆光与真实光影色彩。** 「原彩直出」在自动白平衡时保留现场灯光的冷暖氛围，通过主体加权测光、高饱和亮部保护与局部影调恢复留住暗部层次和真实质感，成片采用 Display P3 广色域；顶部可随时开启「亮彩」（Ultra HDR）与「底片」（DNG）。
- **暗钛金属工业机身与极简操作台。** 取景页采用哈苏中画幅克制工业感设计：深枪灰暗钛金属机身（也可在设置中切换「纯黑暗房」）、极简顶栏开关胶囊、无框悬浮「亮度 / 色调」光学图标键与叠片光学色卡组「风格」按钮，配合中央唯一 3D 快门按键、微振动反馈与镜间快门轻音形成克制统一的操作层级。
- **物理多摄与丝滑连续变焦。** 一键切换 `0.8× / 1× / 2.6×` 等物理焦段；双指捏合取景画面或左右滑动焦段条即可唤出精密对数刻度尺，物理多摄全程 GPU 实时跟手缩放，跨镜通过画面桥接平滑过渡、无黑闪，保持所见即所得构图。
- **叠片风格曲线卡与实时分屏对比。** 右下角叠片光学色卡组「风格」提供原彩、光影、柔光、层次、黑白五种光学曲线：每张卡片直接标出明暗响应曲线与色调特征，切换即有全屏扫过效果，按住右上角 **「按住对比原彩」** 还能在全屏取景器左右实时分屏对照原彩效果。
- **暗房显影、灯箱相册与色票印样。** 按下快门后左下角底片盒实时呈现暗房显影过程并提示完成振动；点开即可在应用内左右对比、三列 120 胶片风格「暗房灯箱」浏览、双指放大至 5×，并可为任意照片自动提取现场 5 色真实光色色票，生成「暖白宣纸」或「暗房炭黑」印样卡片一键保存或分享。
- **高速抓拍与轻量化体验。** 默认单帧高速原彩直出（可选开启「暗光多帧降噪」），取景流畅跟手、零第三方商业库依赖，正式签名安装包仅约 346 KB。

## 设备支持

- **小米 17** 已实测超广角、主摄和长焦三枚物理镜头，原生焦段竖拍 JPEG 为 3072 × 4096。
- **其他 Android 12 及以上设备**能使用哪些镜头和「原彩」，取决于厂商开放的 Camera2 能力。镜头无法提供 RAW 时，会使用系统 JPEG「高清直出」或取景帧「极速快拍」，当前模式会在取景器顶部说明条中显示。
- **Android 14 及以上**可在「原彩」模式开启「亮彩」，让支持 Ultra HDR 的相册和屏幕呈现更通透的阳光与灯光高光。普通相册也能正常打开同一张 JPEG。

## 获取与安装

**直接下载 APK 安装（推荐）：** 前往 [v0.9.1 发布页](https://github.com/AyingAI/truehue/releases/tag/v0.9.1) 下载 `truehue-v0.9.1-release.apk`（页面附有 `.sha256` 校验文件），在 Android 12 及以上手机上直接安装。

> 如之前安装过本地构建的调试版（Debug），首次切换至正式签名版需先卸载旧版再安装；已拍摄并保存在 `DCIM/TrueHue/` 的照片会保留，后续同一签名系列的正式版本可直接覆盖升级。

**从源码构建：** 在发布页下载 `Source code` 并解压。

1. 安装 JDK 17，并通过 Android Studio 的 SDK Manager 安装 Android Platform 35、Build Tools 35.0.0 和 Platform Tools。将 `ANDROID_HOME` 指向 Android SDK 目录。
2. 在手机上打开 USB 调试，用数据线连接电脑，并在手机上确认授权。
3. 在解压后的项目目录运行以下命令。

```sh
./gradlew :app:installDebug
```

Windows 使用 `gradlew.bat :app:installDebug`。如需构建正式签名与 R8 压缩版，可在本地创建 `key.properties`（已加入 `.gitignore` 忽略，无需提交到 Git）配置签名信息后运行 `./gradlew :app:assembleRelease`。

## 拍第一张照片

1. 打开本色相机并授予相机权限。首次进入取景时会弹出使用指南，也可点右上角「？」随时查看。
2. 轻点 `0.8× / 1× / 2.6×` 切换物理镜头，或双指捏合 / 滑动焦段条连续变焦；轻点画面对焦、长按锁定、上下滑动调亮度。
3. 需要微调画风时，可在快门上方打开无框悬浮「亮度」「色调」光学图标键调节拨盘，或点右下角叠片色卡组「风格」，并可按住「按住对比原彩」看清前后的真实差异。
4. 按下中间快门，点左下角底片盒即可在应用内对比细节、在「暗房灯箱」中浏览整卷照片，或制作「色票印样」卡片保存分享。

在右上角「拍摄设置」中可切换「极速快拍」、开启「暗光多帧降噪」「原彩预览」「直方图」「专业拍摄参数」「快门轻音」，以及在「暗钛金属机身」与「纯黑暗房」间切换外观；当前应用版本显示在设置底部。

## 隐私

拍照无需账号和网络连接，仅申请相机与用于快门反馈的振动权限（不申请定位权限，也不写入 GPS 坐标，不申请读写手机全部相册权限）。取景、显影与「色票印样」提取都在手机本地完成，通过 Android 分区存储管理 `DCIM/TrueHue/` 中的成片；仅在你主动点击系统分享或相册打开时，系统才会把所选照片的临时读取权限交给目标应用。

JPEG 和 DNG 会按标准保存拍摄时间、设备型号、镜头与曝光参数。

## 开发与测试

<details>
<summary>展开本地构建和测试命令</summary>

项目包含 Gradle 8.9 Wrapper，零第三方依赖（Java 17，`minSdk 31` / `compileSdk 35`）。以下命令构建调试 APK、运行 Lint，并生成 R8 优化后的正式 Release APK。

```sh
./gradlew :app:assembleDebug :app:lintDebug :app:assembleRelease
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`，Release APK 位于 `app/build/outputs/apk/release/app-release.apk`。`tools/` 目录另保留了 Blender 3D 控件渲染脚本（`render_studio_3d.py`）和快门声合成脚本（`gen_shutter_sound.py`）。

纯 Java 检查使用合成像素和镜头标定参数，覆盖 Bayer 插值、白平衡、色彩矩阵、多帧融合、降噪、滤镜、影调及 HDR 增益图。以下命令另在 256 MiB Java 堆下验证 4096 × 3072 显影。快速检查可以省略 `--full`。

```sh
classes=$(mktemp -d)
javac -d "$classes" \
  app/src/main/java/com/truehue/camera/{BayerPipeline,BurstRawMerger,PhotoFilter,SensorColorMatrix,HighlightMeter,UltraHdrPatcher}.java \
  tests/RawDevelopmentCheck.java
java -Xmx256m -cp "$classes" com.truehue.camera.RawDevelopmentCheck --full
```

在已授予相机权限的小米 17 上运行真机检查。测试会拍照并写入系统相册。

```sh
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w com.truehue.camera.test/com.truehue.camera.LensSmoke
```

- 默认检查三枚镜头的 RAW 预览、JPEG 尺寸、EXIF、Display P3 ICC 配置和 Android 14 及以上的 Ultra HDR 增益图，并验证主摄可保存 DNG。
- 在测试类名前加 `-e exposureOnly true` 可检查高光测光、单帧曝光锁和重建相机会话后的曝光补偿。加 `-e settingsOnly true` 可检查设置、回看和滤镜保存。加 `-e panelsOnly true` 可检查首次启动指南、窄屏顶部按钮和快捷开关。
- 加 `-e regressionsOnly true` 可检查后台取消拍摄、连续拍摄的回调顺序、相册分页和删除范围，以及显影失败时的 DNG 恢复。测试会创建并清理自己的临时样本。
- 请保持手机解锁。如果系统拦截后台启动，在测试输出「正在打开本色相机」时从手机上打开应用。

</details>

## 许可证

TrueHue 使用 [Apache License 2.0](LICENSE)。Gradle Wrapper 保留了上游的许可证和版权声明。
