# 实时宽幅颜色检测 v2

2026-12-05。修复 `06ed326` 的实时检测只读 Y、遗漏已有宽幅颜色能力的问题。此模块只检测，不生成增益或修改像素。没有文件名、视频哈希、固定窗框或照片编号判断。

## 输入与结果

`LumaFrame` 新增默认可空的 `color`，以及默认 false 的 `assumeNeutralBackground`，旧 Y-only 调用仍可编译运行：

- `Yuv420ColorPlanes`：独立 U/V 缓冲区，支持 position、rowStride、pixelStride、交错内存和奇数尺寸。8-bit 4:2:0，矩阵 BT601/BT709/BT2020、范围 FULL/LIMITED 显式给出；不能猜测不明的色彩元数据。
- `RgbColorPlane`：RGB 顺序字节，pixelStride 至少 3；RGBA 可以用步长 4。
- `ArgbColorPixels`：同帧 `Bitmap.getPixels` 的不透明像素数组，支持 offset 和行跨度，适用于相机模块已生成原生坐标 Bitmap 的情况。数组可在 analyze 返回后复用。

三种输入均只在同步调用期间借用，不在历史中保留整帧，不修改输入。坐标必须与 Y 平面一致，不能把裁剪/旋转后的 RGB 与原始 Y 混用。

原有 `measurement`、`temporal` 仍只描述明暗。新增 `color` 包含两方向的色差测量、支持区域比例、有效分箱比例、连续帧数和状态；整体 `status` 可以报告颜色，`luminanceStatus` 保留明暗结论。`color.bands[].axis` 才是颜色变化方向，与明暗配置的 `axis` 独立。

## 宽幅规则及不确定性

在 ROI 两个方向各划 32 个分箱、四个互不重叠条带，限制采样量，计算明亮背景的归一化 R-G/B-G 中位数。沿用照片宽幅分支的色差跨度 12、区域跨度 8、相关 0.75 和至少三区支持；颜色可很强，不再用“饱和度过高”一概丢弃强烈色带。暗字及黑边通过亮度与最小通道过滤。

宽幅分支不要求四个周期、不拟合虚假的正弦周期、不要求相位移动。默认同方向连续三帧有证据，并确认原画面应为白/灰时，输出 `SUSPECTED_BROAD_COLOR_BAND`。前两帧为 `SPATIAL_COLOR_PATTERN`，已包含颜色测量。掉帧超时、换区域/流/颜色解释、缺少颜色或候选消失会重新建立历史。

没有白灰确认时，正常彩色内容和真实色带可能具有相同像素统计，因此只输出“颜色变化待确认”，不会靠多等几帧自行变成干扰。源内容确认必须由功能接入方提供，不能在任意相机画面中写死 true。

## 本轮结果

- 新增 20 项颜色测试，连同原有测试共 174 项 App JVM 测试通过，APK 构建和 Lint 通过。覆盖静止/强色带、纯色度变化、双方向、矩阵/范围、步长、奇数尺寸、ARGB/RGB/只读内存、输入保护、缺色、过期、瞬态和重置。
- 同一真实 MOV，原始 YUV / BT601 FULL / 29 帧 / 原 PTS，无缩放。人工固定幕布内部 ROI 与上一轮一致 `(600,250)-(700,700)`：29 帧都有颜色证据，前 2 帧预热，第 3 帧起连续 27 帧为宽幅色带候选。未修改 ROI 或阈值去追逐输出。明暗分支仍无周期。
- 整幅视频中为 2 帧颜色预热、18 帧宽幅候选、9 帧无明确周期；说明混入幕外背景仍会漏检，不代表自动定位已解决。两个明暗轴配置均得到同样的颜色结果。
- 1600 最长边静态回放 04/06，白灰确认后都报告色带，分别沿 ROWS/COLUMNS；此前 06 的方向和强色过滤缺口得到覆盖。06 的幕布内矩形也有证据。静态回放只检查空间及连续存在，不是运动泛化评估。
- 13 号百叶窗没有颜色候选。20 号有自然色偏：默认未确认模式只报告待确认，不判干扰；错误强制白灰前提仍会报色带，这是已知边界。本轮按用户要求优先贯通彩色检测，保留此反例，不以调高阈值掩盖。

只测同步 analyze 的桌面视频回放，ROI ROWS 中位数约 0.91 ms，P95 约 2.17 ms；整幅首个调用约 217.83 ms。RGB 合成宽色带预热后 P95 在本次 720p/1080p 基准约 3.04/1.46 ms。不同顺序受 JIT 影响，这些数值不是手机帧率或端到端延迟。

本机报告：`build/realtime-replay/4905661f7aa24fe8bdffd84f221d36bb/report/`、`build/realtime-color-photo-results.tsv`、`build/realtime-benchmark/1ea8db55f38e47cd944d4f9ef7c01d05/`。私人视频、照片、解码帧和报告不上传。

## 回放及相机交接

解码工具现默认保留 U/V、矩阵和范围，支持旧 5 列 Y-only 清单和新 9 列 YUV 清单。`--luma-only` 明确关闭颜色；未知元数据必须通过 `--matrix`、`--range` 指定或拒绝输入。

```text
python tools/decode-realtime-video.py input.mov build/fresh-color-video
```

```powershell
./tools/replay-realtime.ps1 -JavaHome '<JDK>' -DependencyCache '<Gradle缓存>' -Manifest 'build/fresh-color-video/frames.tsv' -Region '<输入坐标的幕布区域>' -NeutralBackground
```

相机接入必须补颜色输入，不能仅合入检测器而继续只传 Y。队友的现有联调相机已经会把同帧转成未旋转 Bitmap，可以复用其 ARGB 像素，避免另猜相机 YUV 矩阵。已有“明暗检测”文案应看 `luminanceStatus`，另显示 `color.status`；同帧、区域代数及时间戳检查继续保留。宽幅色差剖面交给修复方独立判断，不可直接当作 RGB 增益。
