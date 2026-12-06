# 本地照片与实时预览修复

「生成修复预览」默认根据当前照片估计干扰。照片模式可指定摩尔纹、彩色横纹或明暗频闪。原图与修复副本仍用同一页面对比，保存最长边 1600 像素的 PNG 副本。

相机取景和拍照使用同一套本地像素算法。预览按 CameraX 帧和区域版本匹配输出，超过 150 毫秒时保留当前原帧。拍照后的检测和修复都使用实际 JPEG，原始 JPEG 单独保留。实时明暗校正需要近期滚动条纹或同帧相位检测支持。实时摩尔纹监测提示可降低空间复核门槛，输出仍从当前帧重新计算。

| 模式 | 算法和参考 |
| --- | --- |
| 彩色横纹 | 在明亮连通区域分栏采样背景，拟合缓变基线。可信的分栏估计在横向插值，修正不同位置的色带幅度。多栏一致的色带伴随明暗变化时，补偿其中与色带相关的亮度分量。参考 [Flicker Suppressor 的非周期表面校正](https://github.com/GianSegugio/flicker_suppressor/blob/main/DOCUMENTATION.md#101-dominant-surface-mode)。 |
| 明暗频闪 | 在各栏的对数亮度剖面上确认共同周期，用本帧拟合相位和增益。二、三次谐波得到多栏支持时会加入拟合，用于修复尖峰和宽窄不均的明暗带。参考 [Flicker Suppressor 的分区残留校正](https://github.com/GianSegugio/flicker_suppressor/blob/main/DOCUMENTATION.md)。 |
| 摩尔纹 | 用亮度引导滤波估计底色。在出现色纹的平坦区域融合平滑底色，并估计与色纹相关的亮度残差。局部亮度方差和原图边缘限制细纹处理范围。参考 [OpenCV 引导滤波源码](https://github.com/opencv/opencv_contrib/blob/4.x/modules/ximgproc/src/guided_filter.cpp) 和 [Capture One 的局部处理流程](https://support.captureone.com/hc/en-us/articles/360002615798-Reducing-Moir%C3%A9)。 |

本地算法位于 `restoration/`，由相机预览、拍照和本地照片修复共用。已配置云端修复的构建仍沿用云端照片修复。强彩色内容边缘、低对比度或接近画面边界的重度摩尔纹可能仍有残留。单张照片上的真实重复纹理和频闪可能难以区分，因此自动亮度修复还检查分栏的背景差异。

## 取景时自动防频闪

对准出现明暗横纹的屏幕，点击「自动防频闪」并保持构图。手机支持手动曝光时，光律以当前自动曝光为基准，比较允许范围内的快门档位，并调整 ISO 尽量保持亮度。使用同一取景区域的原始亮度帧评分，按时间戳确认相机的实际快门和 ISO。试拍期间显示当前取景画面。

找到改善明显的档位后，光律重新测量自动曝光并复查候选，再显示已锁定的快门。画面或条纹变化过大、快门未生效或找不到合适档位时保持自动曝光。点击「恢复自动曝光」可重新对照或换一块屏幕试拍。需要对照快门本身时，可以关闭画面校正预览。此功能面向频闪造成的明暗横纹。

## 复现

桌面用 `kotlinc` 编译 `ArtifactRestoration.kt`、`RowBandRestoration.kt`、`MoireRestoration.kt` 与 `tools/InspectArtifactRestoration.kt`，传入新输出目录、最长边、模式和本地图片路径。图像与前后对照留在本机。640 像素的回放只用于检查近似取景分辨率，不能代替真机从采集到显示的帧率与延迟。
