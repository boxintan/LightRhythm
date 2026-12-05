# 实时明暗条纹与宽幅色带检测：A 的接口

本模块由 A 提供检测能力：输入当前帧的亮度平面及可选颜色数据，输出明暗周期、时间变化证据和独立的宽幅颜色证据。它不修改像素，不计算校正增益，不控制修复强度。当前是纯 Kotlin 工程基线，没有训练好的 AI 模型。v2 的颜色输入及真实样本结果见 [实时宽幅颜色检测](realtime-color-v2.md)。

开发分支为 `feature/realtime-detection`，基于 A 的 `feature/detection-refinement`（`1bb7cc1`）。实现复用该基线中的去趋势和周期搜索函数；接入较旧分支时应合入完整功能分支及其依赖，不要只复制新增文件。

## 接口及所有权

- `model/RealtimeDetection.kt`：输入、配置、测量和状态。
- `detection/RealtimeBandingDetector.kt`：有状态连续帧检测器；每个相机流单独创建实例，在同一串行工作线程调用。
- `detection/RealtimeFrameProfiles.kt`：直接读取 Y 平面；不转 Bitmap，不复制或保留整帧。
- `detection/RealtimeColorBanding.kt`：按需采样颜色、双方向宽幅分析及独立的颜色历史。

`analyze(LumaFrame)` 是同步方法。返回前调用方必须保证输入缓冲区有效且不被修改；返回后模块只保留固定数量的标量历史和一个粗略场景特征，不再访问输入。模块不改变 ByteBuffer 的 position/limit，也不修改其内容；返回的波形数组是独立快照。

CameraX 的调用方可以这样适配（示意代码，本分支不新增 CameraX 依赖）：

```kotlin
// detector 在 analyzer 外创建，不能每帧重新创建。
val detector = RealtimeBandingDetector()

// analyzer 的串行工作线程中；矩阵/范围须来自当前流的已知设置。
try {
    val y = imageProxy.planes[0]
    val u = imageProxy.planes[1]
    val v = imageProxy.planes[2]
    val detection = detector.analyze(
        LumaFrame(
            timestampNs = imageProxy.imageInfo.timestamp,
            width = imageProxy.width,
            height = imageProxy.height,
            buffer = y.buffer.duplicate(),
            rowStride = y.rowStride,
            pixelStride = y.pixelStride,
            region = screenRegionInInputPlane,
            streamId = cameraGeometryGeneration,
            color = Yuv420ColorPlanes(
                ColorPlane(u.buffer.duplicate(), u.rowStride, u.pixelStride),
                ColorPlane(v.buffer.duplicate(), v.rowStride, v.pixelStride),
                matrixForThisStream, rangeForThisStream,
            ),
            assumeNeutralBackground = neutralSourceConfirmed,
        )
    )
    publishDetection(detection)
} finally {
    imageProxy.close()
}
```

`publishDetection`、区域选择和相机代数由接入方实现。若修复/渲染还需要输入图像，接入方必须在关闭前完成独立的数据所有权安排；上述检测用法不能被理解为关闭后仍可读取 ImageProxy。参考 [ImageAnalysis](https://developer.android.com/media/camera/camerax/analyze) 和 [PlaneProxy](https://developer.android.com/reference/androidx/camera/core/ImageProxy.PlaneProxy)。

## 坐标、范围和输出含义

- 所有区域为未旋转输入亮度平面的半开像素坐标 `[left,right) × [top,bottom)`，必须落在有效 crop 内。接入方负责把用户框选和 PreviewView 坐标转换到这里。
- `ROWS` 沿输入 y 方向查找条纹；`COLUMNS` 沿输入 x 方向查找。方向由配置指定，不自动推断显示横竖方向。切换方向需使用对应配置的新实例。
- `buffer.position()` 对应传入宽高的像素 `(0,0)`；支持 rowStride、pixelStride、只读/直接缓冲区和末行省略 padding。不要把已推进到 crop 起点的 buffer 与整图宽高混用。
- `periodPixels` 为输入像素单位，首版搜索整数周期；`phaseRadians` 以 ROI 起点为零点，模型为 `A*cos(2*pi*i/period+phase)`。周期选取的离散化会影响相位精度。
- `periodicLumaComponent` 长度等于 ROI 的检测轴长度，是去均值的拟合周期成分；正值为疑似亮带。它是编码亮度 0..255 上的诊断测量，**不是线性光亮度、RGB 调制或修复增益**。
- `spatialScore` 是启发式指标，不是概率。`isSuspected` 表示明暗时间候选或已满足条件的宽幅颜色候选，不表示已经确认 LED 成因或可安全修复。`luminanceStatus` 保留独立明暗结论，`color` 保留颜色状态。
- 只传 Y 时，`color.status=NO_COLOR_DATA`，不能解释为颜色正常。RGB 字节平面、`Bitmap.getPixels` 的 `ArgbColorPixels` 和显式矩阵/范围的 YUV420 都可接入；输入必须对应同一帧、同一坐标。
- 每个结果携带原帧时间戳、streamId、尺寸、区域和轴。接入方必须让修复/显示对应正确帧，不能用旧结果替代当前帧估计。

## 实际处理

1. 验证平面范围和时间戳；同一流中重复/倒序帧返回 `STALE_FRAME`，不改变跟踪状态。
2. 将 ROI 划成四个不重叠条带，每带最多抽取 32 个跨轴位置，保留检测轴上的每一个像素位置。不做整幅摩尔纹或局部多尺度扫描。
3. 对分区行/列轮廓去缓慢趋势，以自相关寻找周期，要求多区一致，并验证周期正弦拟合的解释比例。
4. 建立跟踪后在上一周期附近搜索，每 8 次有效候选搜索刷新一次全范围搜索；跟踪搜索失效立即重新搜索，不沿用旧波形。
5. 每帧重新测量相位和幅度；时间比较将相位锚定在 ROI 中心，减少整数周期量化产生的虚假相位变化。只保存最近 8 个相位样本。
6. 至少积累 4 个连续有效候选，并有至少 0.08 周期的近期相位行程和两次有效相位变化（单次至少为行程门限除以窗口内间隔数），才输出 `TEMPORAL_CANDIDATE`。单次跳变不升级；停止变化后证据随历史窗口过期。首次建立证据存在预热等待，并非打开相机立即可信。
7. 使用去除拟合周期后的四区 × 16 轴向分箱特征检查粗略内容变化；全局均值突变另作曝光变化检查。明显变化时清空跟踪，当前帧不输出可沿用的测量。

上述为明暗分支的工程参数，不是从现有照片训练出来的阈值。明暗默认周期 4..128 像素且至少 4 个周期，ROI 轴长 64..2160、跨轴宽至少 32。颜色分支独立沿两方向抽取 32 个分箱，不要求周期或相位移动；详细条件见 v2 文档。超出数据条件不可当成正常阴性。

## 接入方如何处理状态

| 状态 | 含义 |
| --- | --- |
| `SPATIAL_CANDIDATE` + `WARMING_UP` | 有空间周期，历史尚不足 |
| `SPATIAL_CANDIDATE` + `STATIONARY_OR_UNRESOLVED` | 周期稳定但时间证据不足；既可能是真实纹理，也可能是近同步的静止干扰 |
| `TEMPORAL_CANDIDATE` | 有多区周期和近期相位变化；仍需修复模块自己的应用条件 |
| `UNSTABLE_SCENE` | 明显内容/曝光变化，当前帧测量无效，重新预热 |
| `LOW_AMPLITUDE` / `NO_CLEAR_PERIODICITY` / `INCONSISTENT_REGIONS` | 本次没有满足约束的候选，不持有旧增益或旧位置 |
| `INSUFFICIENT_DATA` / `STALE_FRAME` | 输入不适用或过期，不是没有干扰的证据 |
| `SPATIAL_COLOR_PATTERN` | 测得宽幅颜色变化，尚在建立历史或未确认白灰原画面 |
| `SUSPECTED_BROAD_COLOR_BAND` | 白灰原画面前提下，颜色空间支持与连续帧证据达标 |

`reset()`、相机几何/streamId/尺寸/区域变化、超过 250 ms 的帧间隔会重新建立跟踪。自动曝光/白平衡、缩放、旋转约定或镜头切换等元数据变化，接入方已知时应主动换 streamId 或 reset；不能指望粗略场景检测发现所有变化。

## A/B 工作边界

A 提供此检测器、检测输出含义、合成连续帧回归及检测时间测量。B/相机集成方提供稳定 Y 平面、区域映射、调度、时间戳和处理后的显示链路。修复负责人自行将检测证据转换为增益、限制力度并验证像素修改；拍照结果重新估计、对比和保存由功能集成方对接。

## 已知局限及真实验证要求

- 当前支持明暗周期和宽幅色带；没有提供实时摩尔纹、自动屏幕定位、光流或神经网络推理。宽幅颜色分支不输出颜色周期或修复增益。
- 正弦基线对窄脉冲、多种周期叠加、非周期宽带和长周期可能漏检。编码 Y 上的幅度不能直接用于 RGB 物理校正。
- 静止周期不会仅凭持续存在就升级为时间候选；同样也会漏掉时间窗口中近同步、位置不变的真实干扰。
- 运动的真实周期纹理、字幕滚动或显示内容变化仍可能模拟相位变化。分区均值和粗略内容特征无法证明场景未变，也不能替代真实运动估计。
- 相位每帧只能观察到模 2π 的变化，快速移动/丢帧有时间混叠；目前没有估计真实灯光频率或传感器逐行曝光时间。
- 目前只有一段用户真实开发视频，没有独立真实验证集。桌面回放不构成真机延迟或 30 fps 证明；未确认原始内容颜色时不能把色差直接认定为干扰。

后续需分别录制：真实条纹、百叶窗、文字、反射、快速平移、曝光切换、近静止干扰及屏幕内容滚动；按整段视频/场景隔离开发与验证。先固定算法，再测未见场景。

## 复现

常规验证：`gradlew --offline :app:testDebugUnitTest :app:assembleDebug :app:lintDebug -PdetectionVerification=true`，环境需设置 JAVA_HOME 和 ANDROID_HOME。

桌面基准（PowerShell）：

```powershell
./tools/benchmark-realtime.ps1 -JavaHome '<JDK目录>' -DependencyCache '<Gradle modules-2/files-2.1目录>' -PrivatePhotoDirectory '<可选本地照片目录>'
```

脚本每次新建 `build/realtime-benchmark/<随机编号>`，输出逐帧时间和汇总；先预热 60 帧，再测 120 帧。合成画面生成和照片解码不计时。可选照片仅解码到内存，不复制、不修改原文件；重复同一张照片只检查“没有凭空产生时间变化”，不代表真实视频正确率。报告及私人素材不提交仓库。

## 2026-12-05 首版验证

- 29 项新增实时检测 JVM 测试通过；全部 App JVM 共 154 项，失败/错误为 0。覆盖移动/静止条纹、单次跳变、证据过期、不同历史窗口的慢速相位变化、非整数周期量化、噪声、区域不一致、Y 平面步长与裁剪、输入不变、过期帧及重置。
- debug APK 构建通过；Lint 无错误、21 项警告。本轮没有运行 Android 仪器测试或实体相机。
- 20 张现有照片各静态重复 12 帧，共 240 帧，没有被升级为时间变化候选，输入缓冲区保持不变。其中包括 13/20 号百叶窗。静态重复只验证时间判据，没有证明百叶窗移动时也不会误判。

桌面 JBR / JVM 的合成移动明暗条纹基准如下，每种尺寸预热 60 帧，测量后续 120 帧：

| 输入 | 中位数 | P95 | 最大值 |
| --- | --- | --- | --- |
| 1280×720 | 0.2315 ms | 0.4390 ms | 1.2070 ms |
| 1920×1080 | 0.3936 ms | 0.6646 ms | 0.8913 ms |

本次进程第一个实例的首次调用为 89.7487 ms，未混入预热后的表格。其他用例包括静止周期纹理与干净渐变。以上只测同步 `analyze()`，不包含取帧、图像生成/解码、GPU 显示或跨线程传递，受宿主机/JIT 影响，不能推导手机首次延迟或取景帧率。

最终本机基准目录为 `build/realtime-benchmark/98fea17e197d4f3dbbdda5e4a2092bc8/`，含 `summary.csv`、`timings.csv` 和 `static-photo-replay.csv`。真实视频泛化、真机检测耗时、端到端取景延迟及 AI 模型仍待后续工作。

随后收到首个真实 MOV 样本，已在不改动本基线的情况下逐帧回放：可见的宽幅彩色问题未被实时明暗模块检出。输入、输出、局限和解码/回放复现步骤见 [真实视频回放记录](realtime-video-evaluation.md)。
