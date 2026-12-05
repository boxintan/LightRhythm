# 云端修复模块（初赛临时方案）

2026-12-05，分支 `feature/remote-repair`。

## 定位

初赛期间把整张照片交给外部视觉模型修复，**不经过任何本地算法**。整个模块放在
`app/src/main/java/com/example/lightrhythm/remote/`，与 A 的检测、B 的修复算法零耦合，
后续换成正式算法时直接删掉这个包、改回一行即可。

## 开关方式

默认关闭。只有在 `local.properties`（已在 `.gitignore` 中）填了接口地址和密钥时才启用：

```properties
remoteRepairBaseUrl=https://your-endpoint/v1
remoteRepairApiKey=sk-xxxx
remoteRepairModel=gpt-image-1
```

`app/build.gradle.kts` 把这三项写进 `BuildConfig`，运行时不读取文件。
地址或密钥任一为空 → 模块保持关闭，App 行为与之前完全一致。

切换点只有一处，`PhotoViewModel`：

```kotlin
private val pipeline = PhotoProcessingPipeline(selectPhotoProcessor())
```

`selectPhotoProcessor()` 在 `remote/ProcessorSelection.kt`。

## 结构

| 文件 | 职责 |
| --- | --- |
| `RemoteRepairConfig` | 配置与开关判断；默认提示词要求「只去横带、内容不变」 |
| `RemoteRepairClient` | 可替换的接口边界 |
| `OpenAiImageEditProtocol` | multipart 组装、响应解析（纯 Kotlin，可单测） |
| `OpenAiCompatibleClient` | `HttpURLConnection` 调 `/images/edits`，不新增依赖 |
| `RemoteRepairProcessor` | 实现 `PhotoProcessor`：编码 JPEG → 调用 → 解码结果 |
| `ProcessorSelection` | 云端/本地的唯一选择点 |

接口按 **OpenAI 兼容格式**（`POST {baseUrl}/images/edits`，`response_format=b64_json`）实现，
换服务商通常只改 `local.properties` 里的三项。

## 验证范围

- 单元测试 11 个：multipart 组装、b64/url 解析、异常响应、配置开关、端点拼接
- 与现有 App 代码的集成编译通过（Android 桩库）

**未验证**：真实接口调用。没有密钥和网络环境，实际往返、返回图解码、耗时都需在真机
上用真实配置确认。

## 必须知道的限制

1. **照片会离开设备**，发送到配置的服务商。演示时应在界面或讲解中说明。
2. **生成式模型会重画细节**，不是确定性修复。文字、表格线、人脸可能被改动。默认提示词
   已要求保持不变，但模型不保证遵守。
3. **延迟**：单次请求通常数秒到数十秒，界面上的「修复预览耗时」会明显变长。
4. **费用**：按服务商计费。
5. 密钥一旦打进分发的 APK 就等于公开，因此只放在本地 `local.properties`，不随仓库分发。

## 撤销

删除 `app/src/main/java/com/example/lightrhythm/remote/`、`app/src/test/.../remote/`、
本文档，并把 `PhotoViewModel` 那一行改回 `PhotoProcessingPipeline(BandingPhotoProcessor)`。
`build.gradle.kts` 里的三个 `buildConfigField` 也可以一并删掉。
