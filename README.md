# 本色相机 · TrueHue

TrueHue 是一款开源 Android 相机，尽量保留现场光线的冷暖、物体的颜色和暗部层次。可以直接拍照，也可以记下打动你的一种颜色。

**Android 12 及以上 · 正式版已在小米 17 三枚后置镜头上测试**

[获取与安装](#获取与安装) · [功能与手感](#功能与手感) · [设备支持](#设备支持) · [v0.9.1 更新说明](CHANGELOG.md)

![本色相机 TrueHue 封面插画，手机取景中是雨后街巷和暖色灯光](assets/truehue-cover.webp)

## 功能与手感

下文介绍开发版。已发布的 v0.9.1 仍使用五种风格，尚未包含新版影调和实时拾色。

- **夜街、逆光与真实光影色彩。** 「原彩直出」在自动白平衡时保留现场灯光的冷暖氛围，通过主体加权测光、高饱和亮部保护与局部影调恢复留住暗部层次和真实质感，成片采用 Display P3 广色域。支持的镜头可在顶部开启「亮彩」（Ultra HDR）与 RAW 底片（DNG）。
- **拾色和陶瓷快门（开发版）。** 快门外环和右下角色扇展示取景画面的五种代表色。轻点「拾色」，在画面上点按或滑动，放大镜跟随手指，快门外环收拢为当前取样色。滑动时只移动取样点，不会改变对焦、亮度或焦段。辅助线和直方图暂时隐藏，点「收起」或系统返回键即可恢复。
- **物理多摄与连续变焦。** 点按 `0.8× / 1× / 2.6×` 等物理焦段，或双指捏合、滑动焦段条连续变焦。向远处拉近时先实时裁切，手势短暂停稳后再切到合适的镜头。切镜保留手动曝光补偿，等新镜头首帧就绪再开放快门。
- **同一画面，三档明暗。** 左上角的影调菜单并排显示同一帧中心区域的三张小样。切换时保持取景框、焦段和底片设置。三档使用同一套色彩处理，通过明暗反差区分。
- **暗房显影、灯箱相册与色卡。** 拍摄后点左下角缩略图，可以看到本次拍摄的显影预览。成片就绪后，可左右翻看、双指放大至 5×，或进入三列「暗房灯箱」。点「色卡」即可复制五枚代表色的色号，选「暖白宣纸」或「暗房炭黑」保存和分享。
- **高速抓拍与轻量化体验。** 默认单帧高速原彩直出（可选开启「暗光多帧降噪」），取景流畅跟手、零第三方商业库依赖，正式签名安装包仅约 346 KB。

## 设备支持

- **小米 17** 已实测超广角、主摄和长焦三枚物理镜头，原生焦段竖拍 JPEG 为 3072 × 4096。
- **其他 Android 12 及以上设备**可用的镜头和显影方式取决于厂商开放的 Camera2 能力。镜头无法提供 RAW 时，会使用系统 JPEG「高清直出」或取景帧「极速快拍」，可以在拍摄设置中查看当前模式。
- **Android 14 及以上**可在「原彩直出」模式开启「亮彩」，让支持 Ultra HDR 的相册和屏幕呈现更通透的阳光与灯光高光。普通相册也能正常打开同一张 JPEG。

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

1. 允许相机权限后即可直接拍摄。点右上角设置里的「新手指南」可查看用法。
2. 轻点焦段切换镜头，双指捏合连续变焦。普通取景时轻点对焦、长按锁定、上下滑动调亮度。
3. 点左上角切换影调。选择「柔光」或「光影」后，按住「对比原彩」查看左侧原彩和右侧当前效果。焦段两侧可分别调节亮度和冷暖。
4. 想记录一种颜色时，先点右下角「拾色」，滑动选好位置。轻点色号可复制按下时已显示的值，例如 `#1A729E`。快速移到另一处后，新取样完成前不会复制上一处的值。需要拍照时，保持构图再按快门。色扇展开和颜色过渡遵循系统动画设置。
5. 点左下角照片进入相册，轻点照片下方的色条打开色卡。点单枚色票复制其 HEX 色号，或一次复制成片五色，每行一个。拾色照片有一枚加长、带圆点的色票。另存或分享的色卡也会标明每枚色票的色号。原照片和 DNG 上不会添加标记。

### 怎么选影调

| 眼前的画面 | 选择 | 画面变化 |
| --- | --- | --- |
| 明暗自然，想记录颜色 | 原彩（默认） | 保留基础显影，不再叠加反差 |
| 窗边人脸半明半暗，阴影太重 | 柔光 | 提亮阴影、压低亮部，减小反差 |
| 天阴或光线平，画面发灰 | 光影 | 加深阴影、提亮亮部，拉开反差 |

影调不会修复已经过曝的部分。整张画面偏亮或偏暗时，先调亮度。白墙偏黄或偏蓝时，先检查色调。默认用自动白平衡，需要固定色温时可以从灯光、日光或阴天开始，再滑动微调。取景和系统 JPG 的冷暖是近似效果。

应用记住上次的选择。升级后，旧版「层次」和「光影」使用新的「光影」，旧版「黑白」回到「原彩」。原有照片不会重新处理，相册仍显示拍摄时的名称。

### 为什么取景和成片的色号可能不同

色号使用 **sRGB** 的 `#RRGGBB` 表示。广色域照片的色票会转换为 sRGB，超出 sRGB 的颜色可能无法完全呈现。原图的色彩空间保持不变。

拾色记录画面中的**位置**，移动相机时取样点不会追踪物体。取景时计算放大镜中心 5 × 5 像素的平均色，回看时按拍摄方向在最终 JPG 的缩略图上重新采样。取景和显影使用的图像数据不同，曝光、白平衡和取样范围都可能有差异。

如果按快门前已显示该位置的色号，且它与成片取样值不同，色卡里会并排显示「取景」和「成片」，点按可分别复制。快速移动后若新位置还没有显示色号，只保留位置。复制五色、保存或分享色卡均使用成片颜色。取样位置和取景色号仅保存在本机应用数据中，在应用内删除照片时一并移除。选墙漆或面料时仍需核对实物。

右上角的拍摄设置可以调整快拍、暗光多帧降噪、原彩预览、直方图、专业拍摄参数、快门轻音和背景外观。

开启「原彩预览」后，手机和画面停稳约 0.9 秒才开始生成一张 RAW 预览。场景不变时会沿用这张预览。移动手机、画面明显变化或调整构图时会恢复实时取景，五色色卡仍会更新。

### 怎样确认保存了 RAW

「原彩直出」用 RAW 数据生成 JPG。需要保留后期修图的底片时，点顶部「RAW 关」切到「RAW 开」。快拍或当前镜头无法输出 RAW 时会显示「仅 JPG」，回到支持的模式后会恢复你的选择。

在相册里打开单张照片，看到「JPG + RAW」表示同目录有同名 DNG。影调和数码裁切应用于 JPG，DNG 保留完整传感器画面。暗光多帧合成时，DNG 保存首张有效曝光。若单帧显影失败，相机会尝试保留原始底片。

## 隐私

拍照无需账号和网络连接，仅申请相机与用于快门反馈的振动权限（不申请定位权限，也不写入 GPS 坐标，不申请读写手机全部相册权限）。取景、显影和色卡提取都在手机本地完成，通过 Android 分区存储管理 `DCIM/TrueHue/` 中的成片；仅在你主动点击系统分享或相册打开时，系统才会把所选照片的临时读取权限交给目标应用。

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
  app/src/main/java/com/truehue/camera/{BayerPipeline,BurstRawMerger,PhotoFilter,SensorColorMatrix,HighlightMeter,UltraHdrPatcher,ScenePalette,LivePicker,PreviewMotion}.java \
  tests/{RawDevelopmentCheck,ColorFidelityCheck,ScenePaletteCheck,LivePickerCheck,PreviewMotionCheck}.java
java -cp "$classes" com.truehue.camera.ColorFidelityCheck
java -cp "$classes" com.truehue.camera.ScenePaletteCheck
java -cp "$classes" com.truehue.camera.LivePickerCheck
java -cp "$classes" com.truehue.camera.PreviewMotionCheck
java -Xmx256m -cp "$classes" com.truehue.camera.RawDevelopmentCheck --full
```

`ColorFidelityCheck` 使用 288 种合成 RAW 中间调色块，在 sRGB 和 Display P3 下比较输入与输出的 OKLab 色相角，并检查相同输入在 23 mm 和 60 mm 参数下是否平白改变颜色。另测 35,937 个 sRGB 色样、5,202 条亮度渐变和 2800–8000 K 的白点连续性。此项不包含真实传感器、镜头或屏幕，不能替代实拍色卡测试。

编译 Debug 后，可在电脑上检查焦段边界、连续倍率与重复焦段的镜头选择。

```sh
cp_zoom="app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes:$ANDROID_HOME/platforms/android-35/android.jar"
zoom_classes=$(mktemp -d)
javac -cp "$cp_zoom" -d "$zoom_classes" tests/LensSelectionCheck.java
java -cp "$zoom_classes:$cp_zoom" com.truehue.camera.LensSelectionCheck
```

### 拾色速度与准确性

`LivePickerCheck` 对照合成像素，检查四角、快速转向、末次触点、退出重进、静止和移动时的刷新策略。输入频率、帧率及传输时序均为模拟条件，不能用来推断手机的实际延迟。

手机上需要先给调试版授予相机权限。以下检查会自动切换到拾色，依次进行 40 次跨区取样和 180 次跟随显示帧的连续拖动。它不会拍照，也不会修改剪贴板。

```sh
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w -e pickerOnly true com.truehue.camera.test/com.truehue.camera.LensSmoke
```

报告记录触摸事件分发到界面即将绘制正确位置和色号的 P50、P95、最长更新间隔与松手等待时间。连续滑动时，新的位置可以覆盖尚未绘制的旧位置，因此还需看有效绘制数和最长间隔。该指标不含摄像头曝光、屏幕扫描或手指接触到事件分发的时间。建议分别在明亮和昏暗环境下，沿两块不同颜色的材料交界线轻拖、急停，再固定指尖平移手机，确认放大镜、快门色环和色号一致。

### 拍摄与相册回归

在已授予相机权限的小米 17 上运行以下检查。默认测试会拍照并写入系统相册。

```sh
./gradlew :app:installDebug :app:installDebugAndroidTest
adb shell am instrument -w com.truehue.camera.test/com.truehue.camera.LensSmoke
```

- 默认检查三枚镜头的 RAW 预览、JPEG 尺寸、EXIF、Display P3 ICC 配置和 Android 14 及以上的 Ultra HDR 增益图，并验证主摄可保存 DNG。
- 加 `-e previewOnly true` 可在固定手机和静止场景下测试原彩预览。用例给应用注入 10 秒模拟转动信号，检查静态预览及时撤下、移动时快门可用、停稳后预览恢复，全程不保存照片。还需实际手持平移、转动，并让被摄物体移动，确认画面跟随。
- 加 `-e framingOnly true` 可检查三档小样、切换影调前后的取景框、焦段、底片设置，以及切镜时的曝光补偿、连续点按和取景器复用，此项不会保存照片。加 `-e allDng true` 可单独运行三枚镜头的实拍及 DNG 校验。
- 在测试类名前加 `-e exposureOnly true` 可检查高光测光、单帧曝光锁和重建相机会话后的曝光补偿。加 `-e settingsOnly true` 可检查设置、回看和影调保存。加 `-e panelsOnly true` 可检查首次启动指南、窄屏顶部按钮和快捷开关。
- 加 `-e regressionsOnly true` 可检查后台取消拍摄、连续拍摄的回调顺序、相册分页和删除范围，以及显影失败时的 DNG 恢复。测试会创建并清理自己的临时样本。
- 请保持手机解锁。如果系统拦截后台启动，在测试输出「正在打开本色相机」时从手机上打开应用。

</details>

## 许可证

TrueHue 使用 [Apache License 2.0](LICENSE)。Gradle Wrapper 保留了上游的许可证和版权声明。
