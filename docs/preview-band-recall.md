# 实时预览彩带检测交接

分支 `feature/preview-band-recall` 从 `feature/preview-band-net` 的 [b1530a7](https://github.com/boxintan/LightRhythm/commit/b1530a755b29261958a8f9d15262b52c080f0caa) 建立。本轮只优化实验版实时预览的彩带候选。原模型权重、训练输入生成规则、拍后修复和普通版的判定规则保持原样。旧模型和移动强彩带流程见[上轮交接](preview-band-model.md)。

## 先复现

从仓库根目录运行以下命令。Windows 使用 Android Studio 自带的 JBR、Android SDK 37 和 Python 3.10+。先指定 `JAVA_HOME` 和 `ANDROID_HOME`。审计只使用 Kotlin 和 Python 标准库，不需要训练、私有素材或密钥。

```powershell
git fetch origin feature/preview-band-recall
git switch feature/preview-band-recall
git pull --ff-only origin feature/preview-band-recall
.\gradlew.bat --version
python tools/preview-band/run.py audit --start 10000 --end 12000 --compare
python tools/preview-band/run.py audit --start 8500 --end 10000 --compare
python tools/preview-band/run.py audit --start 20000 --end 24000 --compare
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat -PbandModelLab=true :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
```

`--compare` 在相同场景上先跑原先的行优先逻辑，再跑本分支的逻辑。输出位于 `build/preview-band/baseline-起点-终点.tsv` 和 `audit-起点-终点.tsv`，区间不含终点。本轮还单独编译了原提交，核对了三组基线报告，逐行一致。以后若变更共享算法或模型，仍需用对应的旧提交核实基线。

安装 `app/build/outputs/apk/debug/app-debug.apk` 后打开「光律彩带实验版」的「实时修复」。普通构建不启用本次改动。实验包 A 和 B 在普通路径共享选轴后的候选图，A 使用单位增益，B 使用模型增益。移动强彩带补充路径仍只在 B 显示校正。**对比新旧检测应使用两次构建或上述配对审计**，只切 A/B 不能隔离选轴变化。

## 137 个漏检来自哪里

`no_candidate` 表示单帧 `analyzeRestoration` 最终没有返回彩带校正图，也包含分配给摩尔纹的情况。它与界面上独立的颜色状态、自动选区和多帧强彩带跟踪的统计口径不同。

| 原因 | 数量 | 处理 |
| --- | ---: | --- |
| 表头、表格等先通过行检测，列未检查，真正的列彩带又触发了摩尔纹判断。改选列即可找回 | 119 | 对可信度不足的行候选补查列，先定方向再检查正交方向的摩尔纹 |
| 列彩带叠加课件底色突变，触发原先的硬边拒绝规则 | 12 | 在高置信度下按分区差分取中位数，排除色块跳变，重新估计连续色带。仅使用共同色差信号 |
| 正确方向仍被正交方向的色块边界分流到摩尔纹 | 5 | 只对可信彩带且无独立摩尔纹证据的画面，排除孤立的大色差台阶。仍检查连续的高频变化 |
| 弱行彩带被原强度下限过滤 | 1 | 要求五区一致、模型高置信度且原始色差变化平滑 |

代码入口位于 `app/src/main/java/com/example/lightrhythm/restoration/`。从 `PreviewRestoration.estimate` 经 `ArtifactRestoration.analyzeRestoration` 进入 `RowBandRestoration.previewBands`。行置信度低于 0.55 时才复查另一轴，替换已有方向需要列置信度至少 0.90。无行候选时仍按原逻辑查列。新增的弱信号及硬边补充判定也要求至少 0.90。先选择候选再生成整张校正图，模型结果复用。摩尔纹边界判断在 `MoireRestoration.kt`。

## 回放结果

每行只统计有彩带场景。方向判定直接比较 `truth` 和 `candidate`。表内的 B 色差 RMS 使用已知干净参考，越低越好。

| 种子范围 | 有彩带 | 无候选 | 方向错误 | 方向正确 | B 色差 RMS |
| --- | ---: | ---: | ---: | ---: | ---: |
| 10000–11999 目标组 | 1018 | 137 → 0 | 170 → 19 | 711 → 999 | 12.5202 → 8.2868 |
| 8500–9999 旧组 | 757 | 93 → 2 | 137 → 11 | 527 → 744 | 12.4955 → 8.2204 |
| 20000–23999 本轮保留组 | 2003 | 240 → 5 | 331 → 34 | 1432 → 1964 | 12.3407 → 8.5749 |

- 目标组原 137 个缺失候选全部选对方向，137 个的 `b_mse` 均低于 `input_mse`，这部分 RMS 从 18.6903 降至 5.7027。其余方向错误减少了 151 个。保留组原 240 个缺失候选中有 235 个选对方向且误差低于输入。
- 按相同种子比较两版 B，三组有彩带画面分别有 288、217、532 个色差下降，其余持平。三组无彩带画面分别有 982、743、1997 个，B 色差均逐张不变，原先存在的误改仍需处理。审计只估算彩带色差，对没有彩带候选的画面沿用输入值，不计算摩尔纹修复、GPU 像素裁剪或帧间效果。
- `result` 列比较同版 A 与 B 的误差。目标组 B 比本版单位增益 A 差的数量从 104 变为 128，包含本次找回的 13 个场景。即使这 13 个比原始输入好，模型增益仍有优化空间。该指标和新旧版本之间的改善要分开看。
- 真实素材只在本地回放。20 张历史照片中，06 从摩尔纹转为列彩带，其他 19 张回放结果一致。两段课堂录屏分别取 258 和 311 帧，裁出 480×640 取景区，直接运行单帧实验版预览估计。列彩带候选且增益大于零的帧数分别从 95 到 120、149 到 163。画面可能已修复，彩带也会随角度消失，帧数不能当作准确率。
- 普通构建 JVM 测试 324 项通过。实验构建 317 项通过、7 项更新相关用例跳过、0 失败。实验版 APK、Android 测试 APK 构建通过，lint 为 0 错误、25 警告。新增用例覆盖表头、弱彩带、色块、遮挡、摩尔纹和移动强彩带跟踪。未在设备运行本轮 Android 测试。
- 本机 JVM 粗测 `PreviewRestoration.estimate`，种子 12000–12127 预热 3 轮后计时 4 轮，每版各测两次。旧版中位耗时 2.76–2.81 ms，新版 3.14–3.21 ms。旧版 P95 为 4.67–4.99 ms，新版 5.02–5.36 ms。未计相机、完整帧缩放、时序跟踪和绘制，仍需在手机测量。

## 下一位队友可接着做

1. 优先按 `candidate != truth` 查目标组剩余 19 个错向场景。可从渐变 10965、表格 10306、分区 11752 开始。核对两个方向的置信度和原始色差图，避免按编号写规则。可用 `python tools/preview-band/run.py audit --start 10965 --end 10966 --compare` 单独复现。
2. 保留组还有 20262、20960、21004、22690、23168 五个缺失。旧组的 8906 仍缺失，9324 从错误方向且增益为零变为无彩带候选。后续使用这些案例调参时另留新的测试区间，所有合成组都使用同一生成器。
3. 用真实设备在不同教室录制横竖拍、静止与移动彩带、全屏动画及真实摩尔纹。记录自动选区、独立颜色状态、候选方向、实际增益和帧延时。当前工作没有修改 `CurtainLumaProbe` 的独立提示，也没有把旧检测分支的幕布定位补充逻辑接进来。
4. 私人原片保存在本地，报告与安装包留在 `build/` 或 `app/build/`。本分支未合并到 `main`。
