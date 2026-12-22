# 本色相机 · TrueHue

**本色相机，留住让你按下快门的真实颜色。**

TrueHue 是一款开源 Android 相机。默认的「原彩」尽量保留现场光线的冷暖、物体的颜色和暗部层次。遇到喜欢的颜色，可以在取景时拾取它，拍完再从照片里提取一张五色色卡。

**Android 12 及以上** · [下载 v0.9.4 正式版 APK](https://github.com/AyingAI/truehue/releases/download/v0.9.4/truehue-v0.9.4-release.apk) · [版本说明与校验文件](https://github.com/AyingAI/truehue/releases/tag/v0.9.4)

[获取与安装](#获取与安装) · [拍第一张照片](#拍第一张照片) · [同色连拍](#怎么拍一组同色照片) · [设备支持](#设备支持) · [开发与测试](#开发与测试) · [更新说明](CHANGELOG.md)

![本色相机 TrueHue 封面插画，手机取景中是雨后街巷和暖色灯光](assets/truehue-cover.webp)

## 功能与手感

- **原彩直出。** 支持 RAW 的镜头默认用传感器数据生成 JPG，尽量保留夜街的灯光颜色和逆光下的暗部细节。支持的设备可使用 Display P3 广色域和「亮彩」（Ultra HDR）。想保留 DNG 供后期调色，可在[拍摄设置](#如何保留-raw-底片)里单独开启。
- **实时拾色。** 快门外环和右下角色扇展示取景画面的五种代表色。轻点「拾色」，在画面上点按或滑动，放大镜跟随手指，快门外环收拢为当前取样色。滑动时只移动取样点，不会改变对焦、亮度或焦段。点「收起」或系统返回键即可恢复普通取景。
- **物理多摄与连续变焦。** 点按 `0.8× / 1× / 2.6×` 等物理焦段，或双指捏合、滑动焦段条连续变焦。向远处拉近时先实时裁切，手势短暂停稳后再切到合适的镜头。切镜保留手动曝光补偿，等新镜头首帧就绪再开放快门。
- **同一画面，三档明暗。** 左上角的影调菜单并排显示同一帧中心区域的三张小样。切换时保持取景框、焦段和底片设置。三档共用一套色彩处理。显影时尽量保持鲜花、霓虹灯等高亮区域的色相，通过明暗反差区分影调。
- **同色连拍。** 拾色后点「拍同色」，或从相册的色卡里选一种颜色，带着它去找下一个场景。参照色只在取景时提示你，不改变照片。
- **暗房显影、灯箱相册与色卡。** 拍摄后点左下角缩略图，可以看到本次拍摄的显影预览。成片就绪后，可左右翻看、双指放大至 5×，或进入三列「暗房灯箱」。底栏从左到右是分享、色卡、相册和删除。点「色卡」可复制五枚代表色的色号，选「暖白宣纸」或「暗房炭黑」保存和分享。点「相册」可在系统相册中打开当前照片。长按灯箱照片也能找到这些操作。
- **后台显影。** 默认单帧拍摄。开启「暗光多帧降噪」后，光线较暗时会自动采集三到四帧。相机在后台对齐和合成完整分辨率的 RAW，显示「可继续拍摄」时就能按下一次快门。根据手机内存和每张照片的帧数，最多同时处理和排队四张。提示「请稍候」时，等前面的照片释放内存即可继续。

## 设备支持

- **小米 17** 已实测超广角、主摄和长焦三枚物理镜头，原生焦段竖拍 JPEG 为 3072 × 4096。
- **其他 Android 12 及以上设备**可用的镜头和显影方式取决于厂商开放的 Camera2 能力。镜头无法提供 RAW 时，会使用系统 JPEG「高清直出」或取景帧「极速快拍」，可以在拍摄设置中查看当前模式。
- **Android 14 及以上**可在「原彩直出」模式开启「亮彩」，让支持 Ultra HDR 的相册和屏幕呈现更通透的阳光与灯光高光。普通相册也能正常打开同一张 JPEG。

## 获取与安装

从 [v0.9.4 发布页](https://github.com/AyingAI/truehue/releases/tag/v0.9.4) 下载 `truehue-v0.9.4-release.apk`，在 Android 12 及以上手机上打开安装。需要核对文件时，请下载同名的 [SHA-256 校验文件](https://github.com/AyingAI/truehue/releases/download/v0.9.4/truehue-v0.9.4-release.apk.sha256)。

> 从 v0.9.1 正式版可直接覆盖升级。若手机上装的是自行构建的调试版，签名不同会阻止覆盖安装。卸载会清除应用设置、取样位置和同色连拍记录。切换签名前，请先备份需要的照片和底片。

<details>
<summary>从源码构建并安装调试版</summary>

在发布页下载 `Source code` 并解压，或克隆仓库并切换到 `v0.9.4` 标签。

1. 安装 JDK 17，并通过 Android Studio 的 SDK Manager 安装 Android Platform 35、Build Tools 35.0.0、Platform Tools 和 NDK 28.2.13676358。也可用 `sdkmanager "ndk;28.2.13676358"` 补装 NDK。将 `ANDROID_HOME` 指向 Android SDK 目录。
2. 在手机上打开 USB 调试，用数据线连接电脑，并在手机上确认授权。
3. 在解压后的项目目录运行以下命令。

```sh
./gradlew :app:installDebug
```

Windows 使用 `gradlew.bat :app:installDebug`。如需构建正式签名与 R8 压缩版，可在本地创建 `key.properties`（已加入 `.gitignore` 忽略，无需提交到 Git）配置签名信息后运行 `./gradlew :app:assembleRelease`。

</details>

## 拍第一张照片

1. 允许相机权限后即可直接拍摄。首次进入取景时会短暂提示快门和拾色的位置，不遮挡取景。点右上角设置里的「新手指南」可查看用法。
2. 轻点焦段切换镜头，双指捏合连续变焦。普通取景时轻点对焦、长按锁定、上下滑动调亮度。
3. 点左上角切换影调。选择「柔光」或「光影」后，按住「对比原彩」查看左侧原彩和右侧当前效果。焦段两侧可分别调节亮度和冷暖。
4. 想记录一种颜色时，先点右下角「拾色」，滑动选好位置。轻点色号可复制按下时已显示的值，例如 `#1A729E`。快速移到另一处后，新取样完成前不会复制上一处的值。需要拍照时，保持构图再按快门。色扇展开和颜色过渡遵循系统动画设置。
5. 点左下角照片进入相册，轻点照片下方的色条打开色卡。点单枚色票复制其 HEX 色号，或一次复制成片五色，每行一个。拾色照片有一枚加长、带圆点的色票。另存或分享的色卡也会标明每枚色票的色号。原照片和 DNG 上不会添加标记。

### 怎么拍一组同色照片

1. 比如你喜欢花店门框的蓝色，点「拾色」并滑到门框。看到色号后点「拍同色」。也可以打开相册里的任意成片，点「色卡」→「拍同色」，再点其中一枚色票。
2. 回到取景后，左上角显示参照色和已保存的张数。画面中有相近颜色时显示「近色」。正常对焦、调节明暗、切换镜头，每按一次快门拍一张。点「结束」退出。
3. 回看这组照片时，点色条旁的「再拍同色」即可接着拍。单独拾色拍下的照片也有这个入口，使用成片中拾取位置的颜色。下次打开相机时不会自动沿用参照色。

「近色」来自取景小样的估计，光线和白平衡都会影响判断。参照色保存在本机应用数据中，随应用内删除照片一起移除。成片的五枚色票仍取自照片，复制和分享色卡时不会混入参照色。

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

### 取景时怎样保持流畅

在右上角的「拍摄设置」中开启「原彩预览」后，手机和画面停稳约 0.9 秒才开始生成一张 RAW 预览。场景不变时会沿用这张预览。移动手机、画面明显变化或调整构图时会恢复实时取景，五色色卡仍会更新。

### 如何保留 RAW 底片

「原彩直出」始终用 RAW 数据生成 JPG。默认只保存 JPG。需要后期调色时，打开右上角的「拍摄设置」，在「拍摄」中勾选「同时保存 RAW 底片（DNG）」，点「完成」。每次拍摄就会保存一张 JPG 和一份 DNG。

应用会记住你的选择，包括升级前的底片保存偏好。极速快拍或当前镜头不支持 RAW 时只保存 JPG，回到原彩直出后自动沿用之前的设置。

在相册里打开单张照片，看到「JPG + RAW」表示同目录有同名 DNG。影调和数码裁切应用于 JPG，DNG 保留完整传感器画面。暗光多帧合成时，DNG 保存首张有效曝光。若单帧显影失败，相机会尝试保留原始底片。

## 隐私

拍照无需账号和网络连接，仅申请相机与用于快门反馈的振动权限（不申请定位权限，也不写入 GPS 坐标，不申请读写手机全部相册权限）。取景、显影和色卡提取都在手机本地完成，通过 Android 分区存储管理 `DCIM/TrueHue/` 中的成片；仅在你主动点击系统分享或相册打开时，系统才会把所选照片的临时读取权限交给目标应用。

JPEG 和 DNG 会按标准保存拍摄时间、设备型号、镜头与曝光参数。

## 开发与测试

### 暗光长焦连拍实测

在同一台小米 17（Android 17）上，用 0.9.3-dev 和 0.9.4 调试包各完成一组暗光长焦四连拍。两组都开启原彩预览、暗光多帧降噪和 DNG 保存，每张分别合成 3、3、4、4 帧。每组都得到四张 3072 × 4096 JPG 和四份 4096 × 3072 DNG。

| 从按下快门开始计时 | 0.9.3-dev | 0.9.4 |
| --- | ---: | ---: |
| 第三张按下到可再拍 | 7.051 秒 | 0.745 秒 |
| 第一张按下到第四张按下 | 8.154 秒 | 1.931 秒 |
| 第一张按下到四张全部写入相册 | 23.279 秒 | 12.505 秒 |

连续拍满四张后仍有等待。本次新版第四张按下后，快门在 5.136 秒后恢复。两组 ISO 范围分别为 1798–1838 和 1876–1908。机型、光照、温度和可用内存均会影响结果。

手机还对同一组合成 RAW 输入分别执行了 Java 和原生计算。8 组多帧融合、24 组颜色与 HDR 对照全部一致。此项验证计算结果，无法衡量真实场景与实拍照片间的色差。

<details>
<summary>展开本地构建和测试命令</summary>

项目包含 Gradle 8.9 Wrapper，零第三方依赖（Java 17、C++17，`minSdk 31` / `compileSdk 35`）。以下命令构建调试 APK、运行 Lint，并生成 R8 优化后的正式 Release APK。

```sh
./gradlew :app:assembleDebug :app:lintDebug :app:assembleRelease
```

调试 APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。配置签名后，正式 APK 位于 `app/build/outputs/apk/release/app-release.apk`。`tools/` 目录包含 Blender 控件渲染脚本和快门声合成脚本。Blender 输出到 `app/build/studio-renders/`，仅将选用的成品资源放入应用。

纯 Java 检查使用合成像素和镜头标定参数，覆盖 Bayer 插值、白平衡、色彩矩阵、多帧融合、降噪、滤镜、影调及 HDR 增益图。以下命令另在 256 MiB Java 堆下验证 4096 × 3072 显影。快速检查可以省略 `--full`。

```sh
classes=$(mktemp -d)
javac -d "$classes" \
  app/src/main/java/com/truehue/camera/{RawKernels,BayerPipeline,BurstRawMerger,PhotoFilter,SensorColorMatrix,HighlightMeter,UltraHdrPatcher,ScenePalette,LivePicker,PreviewMotion}.java \
  tests/{RawDevelopmentCheck,ColorFidelityCheck,ScenePaletteCheck,LivePickerCheck,PreviewMotionCheck}.java
java -cp "$classes" com.truehue.camera.ColorFidelityCheck
java -cp "$classes" com.truehue.camera.ScenePaletteCheck
java -cp "$classes" com.truehue.camera.LivePickerCheck
java -cp "$classes" com.truehue.camera.PreviewMotionCheck
java -Xmx256m -cp "$classes" com.truehue.camera.RawDevelopmentCheck --full
```

`ColorFidelityCheck` 在 sRGB 和 Display P3 下比较合成 RAW 输入与输出的 OKLab 色相角。用 288 种中间调色块检查 23 mm 和 60 mm 参数的一致性，每档影调另测 384 种高亮色块，要求色相误差 P95 不超过 1°、最大值不超过 2°。另测 65,537 个线性输入的 sRGB 编码、35,937 个 sRGB 色样、5,202 条亮度渐变和 2800–8000 K 的白点连续性。此项不包含真实传感器、镜头或屏幕，不能替代实拍色卡测试。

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
adb shell pm grant com.truehue.camera android.permission.CAMERA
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
- 加 `-e kernelsOnly true` 可在手机上对同一批合成 RAW 分别执行 Java 和原生计算，逐像素比较多帧合成、三档影调、四种旋转和 HDR 增益图，并验证 12 位无损打包和高位样本回退。此项不启动相机、不保存照片。
- 暗光长焦四连拍使用 `-e seriesOnly true -e tele true -e shots 4 -e liveRaw true -e dng true -e requireBurst true`。让手机对着同一处较暗的静止场景。测试等长焦测光满足多帧条件后才按下首次快门，后续按快门就绪情况连续拍摄。对比第三张按下到可再拍、首张按下到全部发布的耗时，同时核对各张的实际采集帧数和合成帧数。
- 加 `-e previewOnly true` 可在固定手机和静止场景下测试原彩预览。用例给应用注入 10 秒模拟转动信号，检查静态预览及时撤下、移动时快门可用、停稳后预览恢复，全程不保存照片。还需实际手持平移、转动，并让被摄物体移动，确认画面跟随。
- 加 `-e framingOnly true` 可检查三档小样、切换影调前后的取景框、焦段、底片设置，以及切镜时的曝光补偿、连续点按和取景器复用，此项不会保存照片。在 `TrueHue` 日志中可查看切镜截图完成、新镜头首帧回调、遮罩消失的耗时。加 `-e allDng true` 可单独运行三枚镜头的实拍及 DNG 校验。
- 加 `-e seriesOnly true -e dng false` 或 `-e seriesOnly true -e dng true` 可从拾色进入同色连拍。默认主摄单帧两张，`-e shots 3` 可指定连续拍摄张数（2 至 5），照片会保留在系统相册。逐张检查首帧传感器时间、RAW 帧数、成片顺序、Display P3、HDR 增益图、底片、回看、色卡和退出。反馈、回看小图、快门重新可用和成片发布均从各自按下快门时计时。末张另测回看页分享按钮可用时间，包含轮询等待，不会实际分享。
- 连拍测试加 `-e tele true` 切到长焦并默认启用暗光多帧。可用 `-e multi true` 或 `-e multi false` 单独指定多帧偏好，加 `-e liveRaw true` 打开静态原彩预览。暗光实测可再加 `-e requireBurst true`，检查每张实际收到至少三帧且至少两帧参与合成。光线充足或手机移动时可能达不到条件。测试会打印轮询采样的 Java 堆用量和已分配的原生内存，两者的峰值可能出现在不同时刻。
- 在相册已有本色照片时，给 `panelsOnly` 加 `-e toolbar true`，可检查暗房底栏的图标、点击区域和标签，并在应用缓存中生成 `ui-actions.png` 和 `ui-actions-320.png`。后者使用 320 dp 宽度和 24 dp 字高做布局检查。两张图均只含操作区。
- 在测试类名前加 `-e exposureOnly true` 可检查高光测光、单帧曝光锁和重建相机会话后的曝光补偿。加 `-e settingsOnly true` 可检查设置、回看和影调保存。加 `-e panelsOnly true` 可检查首次启动指南、窄屏顶部按钮、底片偏好的保存与取消，以及快拍和原彩直出之间的偏好恢复。
- 加 `-e regressionsOnly true` 可检查后台取消拍摄、连续拍摄的回调顺序、相册分页和删除范围，以及显影失败时的 DNG 恢复。测试会创建并清理自己的临时样本。
- 请保持手机解锁。如果系统拦截后台启动，在测试输出「正在打开本色相机」时从手机上打开应用。

</details>

## 许可证

TrueHue 使用 [Apache License 2.0](LICENSE)。Gradle Wrapper 保留了上游的许可证和版权声明。
