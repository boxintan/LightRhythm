# 第四轮交接 · 保护课件底色与恢复移动强彩带

分支 `feature/preview-band-color-guard` 基于[第三轮 e0252bd](preview-band-recall.md)。仅用于快门前的「光律彩带实验版」。普通包、拍后 JPEG、相册和自动快门沿用原流程。未合并 main。原理与 A/B 操作见[端侧彩带模型](preview-band-model.md)。

## 变更

- 保留第三轮的选轴、摩尔纹判断和 A 校正图。PreviewRestoration 在选定普通候选后调用 SlideColorGuard。沿传感器扫描方向匹配同位置的邻近像素，排除明暗跳变和明显色块边缘，累积连续变化并去掉线性趋势。将它与拟应用的校正图比较。
- 用 14 → 10 → 1 的小网络预测保留多少原增益。取值 0 到 1，只衰减。有效配对覆盖率低于或等于 32% 时保留第三轮输出，到 55% 才完全采用新判断。特征缺失时保留原判定。早期无覆盖保护版本使两段录屏主方向色度残留增加，故加入这一限制。小幕布可能得不到新增保护。
- 第三轮的通用权重对部分高饱和彩带打分过低，导致时序证据不断清空。VividBandTracker 单独使用 9cab5f4 的冻结权重 VividBandWeights 和原增益公式，保留 0.9 置信度门槛、运动确认、换快门重置及遮罩。没有放宽全局触发条件。
- 普通候选的 A/B 共用方向判断和推理。A 用单位增益，B 用模型强度。强移动补充只在 B 显示。切换 A/B 无法测量运行模型的额外开销。

## 复现

按项目配置 Android SDK 37、Android Studio JBR、Python 3.10+。安装实验包无需训练。训练另需 NumPy。本次为 2.5.1。以下在仓库根目录运行，Windows 用 gradlew.bat 和 python。

```sh
git fetch origin feature/preview-band-color-guard
git switch feature/preview-band-color-guard
./gradlew --version
./gradlew -PbandModelLab=true :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
python3 -B tools/preview-band/run.py train-guard
python3 -B tools/preview-band/run.py audit --start 130000 --end 136000
python3 -B tools/preview-band/test_compare_audits.py
python3 -B tools/preview-band/compare_audits.py /path/to/third.tsv build/preview-band/audit-130000-136000.tsv
```

旧报告应在单独的 e0252bd 源码目录用相同 audit 命令生成。请勿用 --compare 的行优先基线代替第三轮。新模型基于冻结的原候选和增益，用成对干净参考计算最优保留比例。训练种子 100000–119999，验证 120000–123999，有效帧 10070 / 1998。训练只写 build/preview-band，已复现相同权重。换第一阶段权重后需重新训练和评估。

## 单帧色差对照

按同一生成器、同一种子配对。RMS 越低越好。变差指 B 色差大于输入。无彩带误改计入所有非零变化，含肉眼不可见偏差。

| 种子 | 有彩带 | B 色差 RMS | 变差 | 分区底色变差 | 无彩带误改 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 51000–56999 | 2969 | 8.2861 → 8.1826 | 57 → 11 | 41 → 5 | 35 → 17 |
| 71000–76999 | 2958 | 8.3216 → 8.2146 | 59 → 14 | 39 → 7 | 33 → 18 |
| 130000–135999 新留出组 | 3047 | 8.1690 → 8.0691 | 54 → 14 | 33 → 5 | 39 → 20 |

新留出组 B 相对输入 3023 改善、10 持平、14 变差。与第三轮 B 相比 338 改善、2656 持平、53 变差。两个口径要分开。合成结果不能换算为教室成功率。

## 实测与接手顺序

实验版 JVM 327 通过、7 跳过，无失败。APK、测试 APK、lint 任务通过。配对脚本测试 4 项通过。单帧回放的 4 张课堂照片、1 张平板及两段录屏的 685、916 帧普通路径输出与第三轮相同。录屏按 480×640、偏移 120/220、30 fps 重新取样，区别于旧 569 帧。高饱和单独回放 85 帧，触发从 0 恢复到 82，触发帧平均行色度 RMS 从输入 62.05 降至 31.06，重复首帧 0 次触发。素材留在本机。

1. iQOO 13 暂未连接。优先在两间教室验证彩色分区、白底表格、渐变、动画与高饱和彩带，横竖拍、静止、翻页和轻移。自动曝光稳定后录制原图、A、B，另用普通包测帧率、发热、frameToDrawP95Ms。重点检查小幕布覆盖率与临界画面增益跳动。保存 JPEG 无法代表实时效果。
2. 先复查 54550 渐变错轴和 53965、53999 表格漏检。按 b_mse 与 input_mse 比较，同时排查相较第三轮退化的样本。不要按编号特判。下一轮另留新的测试组。
3. 强彩带分支要继续测全屏动画误触发。未取得真机结果前保持实验开关，不建议直接发布。
