# LightRhythm
Android-based LED flicker banding detection and photo restoration

## 光律参赛版

运行 `./gradlew :app:assembleContest`，安装 `app/build/outputs/apk/contest/app-contest.apk`。应用名为「光律参赛版」，包名为 `com.example.lightrhythm.contest`，可以与普通版、预览版和实验版同时安装。原有 GitHub 自动发布渠道保持不变。此构建关闭调试，沿用项目的本地调试签名。后续覆盖安装请使用相同签名。

进入「实时修复」时默认选中 **B AI 辅助**。在普通取景页右上角或开发者模式的控制区点 **A 原算法**，即可用相同的相机设置对比。A 运行基础校正，B 启用常规彩带识别、配色保护，并在符合条件时检测滚动强彩带。切换只清除旧的预览校正结果和模型历史，不重新启动快门试扫。旋转屏幕保留选择，退出取景后重新进入默认选 B。

开关仅作用于实时取景。相册修复、拍照后的精修和本地或云端处理方式沿用原有配置。参赛包的端侧模型无需联网；相册是否调用远程服务取决于构建时的配置。

运行 `./gradlew :app:testContestUnitTest :app:lintContest` 检查参赛版。使用有后摄且已授予相机权限的安卓设备，可运行以下测试，覆盖默认模式、同图推理差异、重建恢复、开发者取景切换及渲染。

```sh
./gradlew -PtestContest=true :app:assembleContest :app:assembleContestAndroidTest
adb install -r app/build/outputs/apk/contest/app-contest.apk
adb install -r app/build/outputs/apk/androidTest/contest/app-contest-androidTest.apk
adb shell pm grant com.example.lightrhythm.contest android.permission.CAMERA
adb shell am instrument -w -e class 'com.example.lightrhythm.camera.ContestPreviewUiTest,com.example.lightrhythm.camera.CurtainCameraUiTest#bandModelComparisonFollowsRepairPreviewInLabAndContestBuilds,com.example.lightrhythm.camera.BandModelGpuTest,com.example.lightrhythm.camera.CurtainRenderingTest' com.example.lightrhythm.contest.test/androidx.test.runner.AndroidJUnitRunner
```

## 端侧 AI 彩带实验版

本分支的彩带候选改进、137 个漏检的复现命令与剩余问题见[实时预览彩带检测交接](docs/preview-band-recall.md)。实验版 A/B 共用新选轴结果，切换时比较修复强度。

运行 `./gradlew -PbandModelLab=true :app:assembleDebug` 可构建独立实验包。在实时取景中切换 A 原算法和 B AI 辅助。普通构建维持原有行为。代码入口、训练复现、效果数据与待测事项见 [交接说明](docs/preview-band-model.md)。

## 实时明暗条纹与宽幅色带检测（开发模块）

纯 Kotlin 的 `RealtimeBandingDetector` 接收相机 Y 平面、可选 YUV/RGB/ARGB 颜色数据和目标区域，分别输出明暗周期与宽幅色带证据。颜色检测不要求相位移动；白灰原画面确认和连续帧证据决定是否报告疑似色带。相机接入与缓冲区约定见 [实时检测接口](docs/realtime-detection.md)，真实视频结果及颜色接口见 [宽幅颜色检测 v2](docs/realtime-color-v2.md)。模块只输出检测证据，没有训练好的 AI 模型。

## App 内检查更新

安装包含此功能的版本后，点击页面右上方的 **检查更新 → 下载新版 → 安装更新**。
第一次安装时，手机可能要求允许“光律”安装应用；完成后会返回并打开系统安装确认界面。
无需电脑、数据线或打开浏览器找下载链接。下载可取消，失败可重试；照片处理不受检查更新影响。

目前更新信息和 APK 仍托管于 GitHub，部分网络仍需要 VPN。App 内更新不会绕过网络访问限制，也不会静默安装。
现有旧版本还没有此入口，需要先通过原下载链接安装一次新版本，以后再从 App 内更新。

### 更新源与校验

CI 会从实际 APK 读取版本信息，发布 `update.json`、APK 和 SHA-256 校验文件；manifest 指向同一发布的固定版本 APK，避免混用版本。
App 只提供更高版本，下载到应用私有缓存，校验长度、SHA-256、应用包名、版本号和当前安装签名之后才开放安装。
安装权限只在用户点击安装时请求。更新不会自动卸载应用或覆盖用户的原始照片。

后续如有国内服务器，可通过 Gradle 参数 `-PupdateMetadataUrl=https://你的域名/update.json` 指定 HTTPS 更新信息地址。
JSON 格式参见 Release 附件 `update.json`；把其中的 `apkUrl` 改为国内 APK 地址，并保持实际版本、大小和 SHA-256 一致。
请使用固定团队签名。仅换信息地址、但仍让 `apkUrl` 指向 GitHub，不能解决手机访问 GitHub 的问题。

## 用手机更新 App（无需连接电脑）

[点击下载最新团队测试版 APK](https://github.com/boxintan/LightRhythm/releases/latest/download/LightRhythm.apk)

1. 代码通过 PR 合并到 `main` 后，GitHub 自动编译并运行单元测试。
2. 等仓库 Actions 中的 `Android build and phone download` 成功后，用手机打开上面的固定链接。
3. 下载 `LightRhythm.apk`，打开文件并确认“更新”。首次通过浏览器安装时，按手机提示允许该浏览器安装应用。

不用插数据线，也不用在自己的电脑上打包。新版本需要确认安装，不会在后台静默更新。
若构建失败，链接继续提供上一次成功发布的版本。每次更新会提高版本号，使用相同的团队调试签名。
本仓库尚未发布成功的首次构建之前，下载链接会暂时不可用。

如果手机上旧版由其他成员的电脑独立签名，首次换用团队测试版可能提示签名不一致；此时需卸载旧版后安装一次（会清除旧版的本地应用数据）。之后可以直接覆盖更新。

## 合并前用手机试预览版

[光律预览版下载页](https://github.com/boxintan/LightRhythm/blob/team-preview-download/README.md)

1. 在自己的功能分支提交代码，发 PR 到 `main` 供评审。需要真机测试时，将同一功能分支合入共享的 `team-preview` 分支并推送，或另开一个以 `team-preview` 为目标的 PR。
2. 等 GitHub Actions 的 `Android build and phone download` 成功，用手机打开上面的下载页。可以在页面核对当前预览的提交和构建记录。
3. 首次安装后，手机上会多出「光律预览版」，可与 `main` 版同时使用。以后从预览版内点击「检查更新」，或重新打开固定下载页。
4. 验证通过后，把原来指向 `main` 的功能 PR 正常合并。团队用 `team-preview` 作为共享候选版，同一时间下载页提供一个包。

预览下载页和版本信息由 Actions 更新，首次发布成功后链接生效。手机下载仍需能访问 GitHub。

### 自动打包维护说明

- `.github/workflows/android.yml`：PR 只检查编译和测试；`main` 发布原来的固定下载包，`team-preview` 使用独立包名并发布为 GitHub 预发行版。
- `LIGHTRHYTHM_DEBUG_KEYSTORE_B64`：仓库 Actions Secret，保存固定的 Android 调试签名文件，不能放进源码。维护者换密钥后，旧版可能无法直接覆盖更新。
- `ciVersionCode` 和 `ciVersionName`：CI 传入的版本信息；本地构建仍默认为 `1 / 1.0`。
- GitHub Release 明确标记为团队测试版，保留每次成功发布的包；固定下载链接始终指向最新成功版本。
- 当前为开发调试包；正式比赛交付或上架前应另行配置正式发布签名。
