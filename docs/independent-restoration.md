# 本地照片与实时预览修复

「生成修复预览」默认根据当前照片估计干扰。照片模式可指定摩尔纹、彩色横纹或明暗频闪。原图与修复副本仍用同一页面对比，保存最长边 1600 像素的 PNG 副本。

相机取景和拍照共用本地校正估计。取景的检测和校正共用同一次像素读取，当前帧的低分辨率校正图由 GPU 绘制时应用。校正图按 CameraX 帧和区域版本匹配，超过 150 毫秒时显示当前原帧。拍照后的检测和修复都使用实际 JPEG，原始 JPEG 单独保留。实时明暗校正需要近期滚动条纹或同帧相位检测支持。实时摩尔纹监测提示可降低空间复核门槛，输出仍从当前帧重新计算。

| 模式 | 算法和参考 |
| --- | --- |
| 彩色横纹 | 在明亮连通区域分栏采样背景，拟合缓变基线。可信的分栏估计在横向插值，修正不同位置的色带幅度。多栏一致的色带伴随明暗变化时，补偿其中与色带相关的亮度分量。实时预览优先拟合传感器行。行方向证据不足时，列方向须达到四个分区一致，并排除原始颜色剖面上的突变边界。参考 [Flicker Suppressor 的非周期表面校正](https://github.com/GianSegugio/flicker_suppressor/blob/main/DOCUMENTATION.md#101-dominant-surface-mode)。 |
| 明暗频闪 | 在各栏的对数亮度剖面上确认共同周期，用本帧拟合相位和增益。二、三次谐波得到多栏支持时会加入拟合，用于修复尖峰和宽窄不均的明暗带。参考 [Flicker Suppressor 的分区残留校正](https://github.com/GianSegugio/flicker_suppressor/blob/main/DOCUMENTATION.md)。 |
| 摩尔纹 | 用亮度引导滤波估计底色。在出现色纹的平坦区域融合平滑底色，并估计与色纹相关的亮度残差。局部亮度方差和原图边缘限制细纹处理范围。参考 [OpenCV 引导滤波源码](https://github.com/opencv/opencv_contrib/blob/4.x/modules/ximgproc/src/guided_filter.cpp) 和 [Capture One 的局部处理流程](https://support.captureone.com/hc/en-us/articles/360002615798-Reducing-Moir%C3%A9)。 |

本地算法位于 `restoration/`，由相机预览、拍照和本地照片修复共用。已配置云端修复的构建仍沿用云端照片修复。强彩色内容边缘、低对比度或接近画面边界的重度摩尔纹可能仍有残留。单张照片上的真实重复纹理和频闪可能难以区分，因此自动亮度修复还检查分栏的背景差异。

## 取景时自动防频闪

打开实时修复后，光律会监测取景中的宽彩带和明暗横纹。多次检测到条纹时会自动试快门。光律优先使用自动定位的幕布范围，也可以在当前取景的中央区域取样。支持手动曝光的相机以当前亮度为基准，试用若干快门并补偿 ISO，测到改善后可在最佳档位附近细调。试扫期间继续显示相机的当前预览。

每个档位仅使用实测曝光和分析帧时间戳匹配的帧。亮度和色度分开评分，亮区采样和分栏中位数可以减弱文字与局部遮挡对评分的影响。锁定前重新测量自动曝光并复查候选。若条纹改善不足、另一类条纹变重、亮度或构图变化过大，恢复自动曝光。同一次连续条纹只试扫一轮，条纹持续消退或重新构图后可以再试。锁定快门后，开启的「修复预览」会继续校正剩余条纹。重新框选会释放已锁定的曝光。

试扫期间可以按快门。光律会结束剩余试扫，等相机确认恢复自动曝光后拍照。已验证并锁定快门时，拍照沿用锁定的曝光。完整试扫需要多个档位的实测帧，试扫被结束到相机恢复自动曝光的时间也取决于设备的请求延迟。

- [Sheinin 等，IEEE ICCP 2018](https://www.cs.toronto.edu/~kyros/pubs/18.iccp.rolling-ac.pdf) 用逐行曝光积分描述条纹。曝光覆盖完整的发光周期时，周期波动在积分中被抵消。[RIFLE 补充材料](https://openreview.net/attachment?id=LPFoqBacji&name=supplementary_material#page=3) 展示 DLP 的时序发光会造成色条纹，因此试扫同时测色度和亮度。
- [Nikon Z8 的高频减闪](https://onlinemanual.nikonimglib.com/z8/en/psm_high_frequency_flicker_reduction_140.html) 与 [Sony α1 的可变快门](https://helpguide.sony.net/ilc/2040/v1/en/contents/TP1000426660.html) 提供在取景中观察条纹并细调快门的流程。[Raspberry Pi libcamera 的开源 AGC 实现](https://github.com/raspberrypi/libcamera/blob/main/src/ipa/rpi/controller/rpi/agc_channel.cpp) 在调整曝光时间时补偿增益。光律根据当前相机的帧率、曝光和 ISO 范围重新构造候选，使用实测评分选择档位。
- [Flickerformer 的论文和实现](https://qulishen.top/project/Flickerformer.html) 使用多帧融合处理滚动频闪。[Flicker Suppressor 的分区校正实现](https://github.com/GianSegugio/flicker_suppressor/blob/main/DOCUMENTATION.md#101-dominant-surface-mode) 作为当前帧上亮面分区和背景估计的参考。

真机对照时保持手机和页面内容一致，等待自动锁定快门，再切换「修复预览」查看逐帧校正。关闭「修复预览」后，可用「暂停防频闪」返回自动曝光，再启用防频闪，比较曝光对彩带的影响。记录 `CurtainAntiFlicker` 的锁定快门和原始帧评分，以及 `CurtainPreview` 的帧率和 P95 绘制延迟。锁定快门后的光学效果需要实际投影与手机。

## 复现

桌面用 `kotlinc` 编译 `ArtifactRestoration.kt`、`RowBandRestoration.kt`、`MoireRestoration.kt` 与 `tools/InspectArtifactRestoration.kt`，传入新输出目录、最长边、模式和本地图片路径。图像与前后对照留在本机。640 像素的回放只用于检查近似取景分辨率，不能代替真机从采集到显示的帧率与延迟。
