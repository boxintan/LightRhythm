# 光律端侧彩带模型 · 接手与验证

> 本文记录原实验分支。继续处理彩带候选和选轴时，请先读[实时预览彩带检测交接](preview-band-recall.md)，其中包含新分支、前后对照命令及待验证场景。

实验分支为 `feature/preview-band-net`，从主线 `28ee391` 开始。开发者可先直接构建，训练好的权重已随源码保存。模型在快门前判断现有算法找到的彩带是否可信，并调节 GPU 的修复强度。它不生成文字或图片，不调用云服务，不需要 API Key。

**2026-12-16 交接**　本轮基于 `9cab5f4` 重训强度回归，补充逐场景审计、慢移彩带识别、局部动画反例和换快门清空历史。第 4 节有本轮对照结果。仍需第 5 节的真机、跨教室和全屏动画验证。请保持实验开关，不要据合成结果决定上线。

## 1. 获取和运行

先按项目要求装好 Android Studio、Android SDK 37 和 JDK。建议用 Android Studio 自带的 JBR，设置 `JAVA_HOME` 与 `ANDROID_HOME` 或在本机的 `local.properties` 中配置 SDK 路径。以下命令从仓库根目录执行，Windows 可用 `gradlew.bat` 和 `python`。

```sh
git fetch origin feature/preview-band-net
git switch feature/preview-band-net
git pull --ff-only origin feature/preview-band-net
./gradlew -PbandModelLab=true :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest
adb devices -l
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```

将 SERIAL 换成目标设备序列号。桌面名称为「光律彩带实验版」，包名为 `com.example.lightrhythm.bandlab`，可与正式版共存。请勿同时指定 teamPreview 或 detectionVerification。普通构建和 release 关闭模型。

打开「实时修复」，对准投影，等自动快门比较结束。保持构图，切换右上角 A 原算法和 B AI 辅助。B 是默认选项。切换只改变绘制时使用的系数，不重启自动曝光、不重新定位。两个选项共用分析和推理开销，适合比较画面。普通候选用相同修复图调整强度。仅补充路径有候选时，A 直通原帧，B 显示校正。比较性能时应另装未开启实验参数的构建。开发者模式中关闭「修复预览」可查看所选快门的未校正画面。

**范围** 仅覆盖实时取景。相册、拍照原始 JPEG、拍后「进一步修复」、自动快门和摩尔纹模块仍按原流程工作。拍后图不一定等于取景截图。普通路径漏检时，仅在自动模式下尝试移动强彩带补充路径。

## 2. 找到代码

- `camera/CurtainCameraActivity.kt` 从当前帧调用 `PreviewRestoration.estimate`。旧 `CurtainStrengthPolicy` 没有接到这条预览路径上。
- `restoration/ArtifactRestoration.kt` 和 `RowBandRestoration.kt` 在长边最多 256 的分析图上先检查行方向，再尝试列方向。候选来自画面的五个分区。
- `restoration/BandFeatures.kt` 从原始和去趋势的轨迹提取 12 个统计量，包含色度能量、峰值比、通道相关性、突变与平滑程度。突变有助于区分彩色表头和缓变彩带。
- `restoration/BandPolicy.kt` 和 `BandWeights.kt` 实现两层 tanh 隐藏层和两个 sigmoid 输出的全连接网络。结构为 12 → 16 → 8 → 2，共 362 个可学习参数，另有 24 个标准化常数。第一项估计当前轴上的干扰可信度，第二项估计相对 A 的目标强度。可信度分数未经真实设备校准。
- 可信度在 0.45 到 0.55 时维持 A。低于 0.45 时渐弱，最低为零。超过 0.55 后逐步采用 0.80–1.18 倍的回归值，0.90 时达到最大权重。偏离 1 不超过 0.03 时保持 A，偏差增至 0.12 时才完全应用该偏差。特征缺失或非有限数回退到原值。相邻帧只平滑强度，方向、流、选区版本、快门版本变化或间隔超过 120 ms 就丢弃历史，不混合文字像素。
- `camera/CurtainPreview.kt` 在 GL 纹理复用前更新 bandScale。只缩放彩带色差，对同一波形带来的亮度补偿只减不增。保留独立明暗修复、区域保护、帧号和 150 ms 过期检查。

### 移动强彩带的补充路径

`camera/VividBandTracker.kt` 只在实验包、自动选区、普通修复没有结果且没有明确摩尔纹或明暗干扰证据时运行。仅分析旋转前的传感器行。用 96 像素长边的小图检查高饱和亮点比例，按 RGB 最大通道的亮度定位封闭四边形。备用定位不会传给自动快门。主路径的普通色差阈值仍是 69，备用路径仅在投影内将其扩到 175。

要求至少 4 个分区支持、主色度幅度至少 25，模型分数至少 0.9。取幕布横向 20%、50%、80% 处校正向量的逐分量中位数，降低局部动画影响。最近 3 次相邻帧变化中有 2 次 RMS 超过 12 即触发。若 3 次均未超过 12，仅当四帧首尾 RMS 超过 12 且首尾距离平方大于三步距离平方和的 2 倍时才判为慢移。遇到选区、尺寸、修复模式、快门版本变化，或间隔超过 150 ms，清除历史。备用路径限于色差校正，GPU 饱和度淡出范围为 150–230。播放动态彩色视频仍可能误判，幕布被截断或色带静止时也可能漏检。

## 3. 从头训练和离线回放

本轮使用 Python 3.12.5、NumPy 2.5.1 和项目 Gradle 9.6.0 自带 Kotlin 编译器。先运行 `./gradlew --version` 获取发行包。训练可在 CPU 上完成，无需私有照片、深度学习运行库或网络推理。

```sh
python3 -m pip install numpy
python3 tools/preview-band/run.py train --test
python3 tools/preview-band/run.py audit --start 8500 --end 10000
python3 tools/preview-band/run.py audit --start 10000 --end 12000
python3 tools/preview-band/run.py replay /path/to/landscape.jpg /path/to/portrait.jpg
python3 tools/preview-band/run.py vivid /path/to/clip/frame-*.jpg
```

训练命令把数据和新权重写入忽略提交的 `build/preview-band/`，不改源码。首次复现最后一行应显示与应用权重是否一致。不同数学库可能有浮点差异。回放使用应用源码中的权重。要替换模型，先检查验证集，再手动复制新 BandWeights.kt 到 `app/src/main/java/com/example/lightrhythm/restoration/`，对照训练打印的 seed 0 输出更新数值一致性测试并重跑全部验证。不要仅为通过测试修改期望值。

训练工具位于 `tools/preview-band/`。SyntheticScenes.kt 生成同一场景的干净参考与退化版，共用文本、表格、彩色底纹、透视、照明与噪声。MakeExamples.kt 复用应用的候选和特征计算。train.py 使用 Adam 优化二分类交叉熵和条件强度回归损失。正标签要求存在合成干扰且候选方向正确。强度目标取相对于干净参考的最小二乘色差系数，限制到 0.80 至 1.18。旧版下限为 1，在真彩带叠加有色背景时无法学会减弱过强补偿。新权重与强度公式必须一起替换或回退。

种子 0–6999 用于训练，其中 5279 个候选进入网络。7000–8499 用于验证，1114 个候选参与，新模型选择第 87 轮。8500–9999 已用于问题分析。冻结候选后另测 10000–11999。后续调参请另留新种子。所有分组共用同一生成器，不能代表未知投影仪。

`audit` 调用应用源码的 Kotlin Float 策略，按左闭右开区间生成 `build/preview-band/audit-起点-终点.tsv`。每行包含种子、类型、真实轴、候选轴、置信度、实际增益、未裁剪理论最优增益、三组 MSE 和相对 A 的结果。可用单个种子和其下一整数作区间复现。未检出和无特征单列，均计入持平。方向正确时，变差按增益大于或小于 1 分成过强和减弱过多。

## 4. 当前证据与局限

下表计算蓝、红两路色差相对干净参考的均方根误差，越低越好。包含未触发的场景，未触发彩带时该项沿用输入。此代理指标忽略最终像素裁剪、摩尔纹与时序处理，不等于成片画质。

旧 B 为 `9cab5f4`，新 B 为本轮实验权重。改善、变差和持平均以同一场景的 A 为基准。

| 种子与场景 | 数量 | 输入 | A | 旧 B | 新 B | 旧 B 改善 / 变差 / 持平 | 新 B 改善 / 变差 / 持平 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 8500–9999 有彩带 | 757 | 18.8765 | 13.0066 | 12.5774 | 12.4955 | 498 / 166 / 93 | 564 / 63 / 130 |
| 8500–9999 无彩带 | 743 | 0 | 5.3762 | 0.1642 | 0.5352 | 470 / 0 / 273 | 470 / 0 / 273 |
| 10000–11999 有彩带 | 1018 | 18.7580 | 13.0345 | 12.6005 | 12.5202 | 664 / 216 / 138 | 745 / 104 / 169 |
| 10000–11999 无彩带 | 982 | 0 | 5.7325 | 0.4859 | 0.3367 | 663 / 0 / 319 | 665 / 0 / 317 |

旧版 166 个退化中，161 个增强过强，4 个减弱过多，1 个方向错误。逐种子对照，新版让这 166 个中的 103 个优于 A，17 个与 A 持平，46 个仍差于 A。另有 17 个新增退化，合计 63 个。旧组无彩带 RMS 从 0.1642 升到 0.5352，须继续保护原始底色。新组 104 个退化中，71 个增强过强，31 个减弱过多，2 个方向错误。新组另有 137 个有彩带场景没有候选，增益模型无法处理。

**优先复现的样本**　旧组无彩带场景中，种子 9281（sections）占新 B 该组 MSE 总和的 63.1%。运行 `python tools/preview-band/run.py audit --start 9281 --end 9282` 可查到置信度约 0.704、增益约 0.915。新组无彩带场景中，11814、11331、10556 均为 split，合计占新 B 该组 MSE 总和约 87%。新组有彩带场景中，增强过强可先查 10391、11968、11997，减弱过多可先查 11343、10791、11941。按相对 A 增加的 MSE 排序选取，不应按种子硬编码策略。

**本轮本地实拍回放**　单张课堂投影的列色度 RMS 为输入 10.2181、A 2.2404、旧 B 2.0946、新 B 2.2034。新 B 增益 1.0106，比旧 B 保守，主轴残留高于旧 B。另一轴 A 为 4.4185，新 B 为 4.4356。照片没有干净参考，单帧不能证明时序效果。私人照片不入库。

**本轮时序回归**　320×240 合成画面，每帧 33 ms，彩带为 1.4 周期、幅度 68 的正弦波。每帧相位变化 +0.18 或 −0.18 rad 时，两方向触发量分别从 0/18 到 15/18。1.3 rad 快移均为 16/18。固定彩虹背景中央 64 像素宽动画的误触发从 8/10 降到 0/10。往返抖动和单次翻页分别保持 0/12、0/9。触发数含预热帧，仅用于核对跟踪逻辑。

### 旧版实拍记录（9cab5f4，本轮缺原片，未复测）

四张课堂实拍参与过方案选择，只用作开发回放。ReplayPreview.kt 使用同一亮区掩码，计算行或列色度中位数去除线性趋势后的 RMS。以下只列彩带方向，指标也会受到原有底色影响，不能推导真实准确率。回放按文件像素存储方向读图，不执行 EXIF 旋转、CameraX 曝光搜索、区域跟踪或帧间平滑。

| 场景 | 方向 | 输入 | A | B |
| --- | --- | ---: | ---: | ---: |
| 网页 | 行 | 14.31 | 2.59 | 2.50 |
| 缓存例题 | 行 | 17.31 | 3.28 | 2.61 |
| 另一张横拍课件 | 行 | 13.94 | 2.90 | 2.83 |
| 竖拍指令课件 | 列 | 15.93 | 1.67 | 0.93 |

高饱和彩虹录屏的 85 帧在旧的 960 长边上限单帧回放中均没有普通彩带候选，83 帧直通、2 帧进入摩尔纹。新增 `vivid` 按文件参数顺序，每帧间隔 33 ms、长边上限 640，执行普通分析和备用跟踪。请传同一段按帧号排序的连续原图，文件名补零。此回放不模拟 CameraX 自动选区、快门试扫、明暗或摩尔纹的时序监测、最终增益平滑和渲染时限。

同一片段在 640 上限下普通路径 85 帧均直通，补充路径在 82 帧生成修复图。仅对触发的 82 帧，按幕布内同一亮区统计的每帧行色度 RMS 均值从 62.05 降到 31.06。重复第一帧 85 次的静态对照为 0 次触发。此录屏含相机界面，参数选择参考过它，85 帧不是 85 个独立场景。高饱和输入还可能超出训练分布，需要另测运动插图、动画和多台投影。

### 本轮构建和测试

实验包 `assembleDebug` 和 `assembleDebugAndroidTest` 通过，JVM 测试 310 通过、7 跳过、0 失败。`lintDebug` 报告 25 项警告、0 错误。未启用实验参数的普通版 JVM 测试 317 项全部通过。API 35 模拟器上 GPU 像素读回、A/B 开关与 4 项渲染用例共 6 项通过。GPU 测试注入固定系数，网络输出另有 Kotlin 与 Python 一致性用例。尚无 iQOO 13 真机性能结论。

```sh
adb -s SERIAL install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s SERIAL shell pm grant com.example.lightrhythm.bandlab android.permission.CAMERA
adb -s SERIAL shell am instrument -w -e class 'com.example.lightrhythm.camera.BandModelGpuTest,com.example.lightrhythm.camera.CurtainCameraUiTest#bandModelComparisonFollowsRepairPreviewInLabAndContestBuilds,com.example.lightrhythm.camera.CurtainRenderingTest' com.example.lightrhythm.bandlab.test/androidx.test.runner.AndroidJUnitRunner
adb -s SERIAL logcat -s CurtainPreview
```

## 5. 接下来怎么验收

1. 在 iQOO 13 和另一间教室各录同一页课件的横拍与竖拍。保持位置，先拍强、弱彩带和无干扰参考，再拍带蓝色表头、渐变和密集数字的正常课件。每段约 5–10 秒，保留实际曝光时间。按投影设备和拍摄场次划分数据，不能拆相邻帧跨训练和测试。
2. 固定取景切换 A/B，记录文字和表格是否失色、彩带残留、帧间跳变。另对普通版和实验版分别采集 fps、frameToDrawP95Ms、correctedFrames 和连续运行发热。日志中的 correctedFrames 代表送入修复路径的帧数，不保证输出像素改变。
3. 用 `audit` 按场景类型检查无干扰样本中 `b_mse` 最高的种子，关注表头、渐变及彩色表格。分别分析新组 104 个增益退化与 137 个漏检，后者需检查候选生成。补测全屏动画、真实快门切换、慢移高饱和彩带，拿到原 85 帧后按顺序重跑 `vivid`。下一轮须保留独立测试集。
4. 本地照片和视频存放于 `datasets/local/`，报告放在 `build/`。不提交私人素材、密钥或 APK。新版本只推送功能分支，验收后再决定合并。
