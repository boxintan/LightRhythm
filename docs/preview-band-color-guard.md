# 第五轮交接 · 复核渐变方向、表格边缘和分区动画

2026-12-17，继续在 `feature/preview-band-color-guard` 上工作，第四轮对照提交为 `1ca4bca`。本轮到额度交接点暂停，仅改实验预览，沿用原权重和下方构建方法。未合并 main。

## 本轮变更及验证

- `RowBandRestoration.kt` 已有强配对列候选时，若行候选未达强置信度且相邻像素配对的行证据低于 0.55，允许改选列。渐变 54550 原先错选行，现在选列。色差 MSE 从输入 40.462、旧 B 58.940 降到 3.718。
- `MoireRestoration.kt` 仅在有竞争彩带的连续性复核中，把孤立色阶的 B−R 跳变阈值从 12 降到 10，仍要求超过两侧变化的两倍，且通过彩带复核。保留独立摩尔纹证据。表格 53965、53999 均从漏检恢复为列彩带，MSE 分别从 50.437、24.087 降到 6.530、2.798。
- `VividBandTracker.kt` 增加左右采样反向变化检查，避免把两侧反向播放的动画当成整行移动彩带。新增同向和反向动画回归。独立合成扫描的 45 组中，误触发从 13 组降到 0 组。全屏同相动画仍可能误判。
- 实验版 `assembleDebug` 通过，`testDebugUnitTest` 共 336 项，329 通过、7 跳过、0 失败。本轮没有连接真机，未重跑 GPU、旧录屏或普通包。下方第四轮实测数据仅作历史参考。

| 合成种子（含首尾） | 有彩带 | 无候选 | 错轴 | B 色差 RMS | B 差于输入 | 无彩带误改 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 51000–56999 诊断组 | 2969 | 2 → 0 | 2 → 1 | 8.1826 → 8.1801 | 11 → 10 | 17 → 17 |
| 150000–155999 新留出组 | 2931 | 1 → 1 | 3 → 3 | 8.0268 → 8.0268 | 12 → 12 | 25 → 25 |

## 下一位队友

1. 在第四轮和当前提交分别运行下方命令，各自保存报告。新留出组汇总未见提升，不应将三例修复外推为整体改善。继续检查 51378 和新组的漏检、错轴，按 `b_mse` 与 `input_mse` 比较。调整后另留新种子。
2. 补测弱方波摩尔纹、临界色阶、整幕同相动画、小幕布。用原 85 帧及两段录屏重放，核对移动彩带召回。重跑模拟器 GPU 和界面测试，再按第四轮清单做 iQOO 13 跨教室性能验收。保持实验开关。

```sh
python -B tools/preview-band/run.py audit --start 51000 --end 57000
python -B tools/preview-band/run.py audit --start 150000 --end 156000
python -B tools/preview-band/compare_audits.py /path/to/v4/audit-150000-156000.tsv build/preview-band/audit-150000-156000.tsv
```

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
