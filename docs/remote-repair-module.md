# 云端修复模块（初赛临时方案）

2026-12-05，分支 `feature/remote-repair`。

## 定位

初赛期间把整张照片交给外部视觉模型修复。整个模块放在
`app/src/main/java/com/example/lightrhythm/remote/`，只通过 A 的公开检测结果和
`PhotoProcessor` 边界与其余代码相连；B 的本地方案在这个分支上不参与，后续换回时直接
删掉这个包、改回一行即可。

## 与 A 的检测的接入方式

```
照片 → A 的 detectBanding() → BandingResult
         ├─ 未检出频闪 → 直接返回 NotApplied，不发起云端请求（不花钱、不传图）
         └─ 检出频闪   → RemoteRepairHint（只保留结论：明暗/彩色、周期行数、受影响的通道）
                        → 拼进提示词 → 云端模型修复 → Preview
```

- 只传递**结论**。A 的 `rowResidual` / `candidateRowOffsets` 含真实场景内容，不是修复增益，
  绝不发给模型，也不参与这里的任何计算。
- 周期取 A 的 `candidatePeriodRows`；纯彩色时取彩色通道的周期。
- 检测在后台线程先执行，云端请求只在 A 判定为疑似频闪之后才发起。
- 想跳过检测强行云端修复，只需把 `RemoteRepairHint.from(detection) ?: ...` 那一行的
  空值分支改成构造一个 hint；当前刻意不提供开关，避免演示时误判为「算法没生效」。

## 开关方式

默认关闭。只有在 `local.properties`（已在 `.gitignore` 中）填了接口地址和密钥时才启用。
初赛当前使用 **火山方舟（Volcengine Ark）**：

```properties
remoteRepairProvider=volcengine
remoteRepairBaseUrl=https://ark.cn-beijing.volces.com/api/v3
remoteRepairApiKey=你的密钥
remoteRepairModel=doubao-seedream-5-0-flash-260915
```

**pro 模型已禁用（2026-12-05，用户要求）**：只要 `model` 里含 `pro`，配置
`usesBannedVolcengineModel` 为真，实际调用会被拒绝并在界面提示
「pro 模型已禁用，请在 local.properties 中改用 flash 模型。」，不会产生费用。
要解除，删掉 `RemoteRepairConfig` 里那段判断和对应测试即可。

`app/build.gradle.kts` 把这四项写进 `BuildConfig`，运行时不读取文件。
地址或密钥任一为空 → 模块保持关闭，App 行为与之前完全一致；
`remoteRepairProvider` 留空按 `openai` 处理。

| provider | 请求形状 |
| --- | --- |
| `volcengine` | `POST {baseUrl}/images/generations`，JSON，`image` 传 `data:image/jpeg;base64,...` |
| `openai`（默认） | `POST {baseUrl}/images/edits`，multipart |

切换点只有一处，`PhotoViewModel`：

```kotlin
private val pipeline = PhotoProcessingPipeline(selectPhotoProcessor())
```

`selectPhotoProcessor()` 在 `remote/ProcessorSelection.kt`。

## 结构

| 文件 | 职责 |
| --- | --- |
| `RemoteRepairConfig` | 配置与开关判断；提示词 = 「内容不变」固定规则 + A 的实测结论 |
| `RemoteRepairHint` | A 的 `BandingResult` 压缩成中立的结论对象，客户端不依赖 A 的包 |
| `RemoteRepairClient` | 可替换的接口边界，接收图片 + 检测结论 |
| `ImageApiJson` | 窄 JSON 转义/取字段，两个协议共用，不引入 JSON 依赖 |
| `OpenAiImageEditProtocol` | multipart 组装、响应解析（纯 Kotlin，可单测） |
| `OpenAiCompatibleClient` | `HttpURLConnection` 调 `/images/edits`，不新增依赖 |
| `VolcengineImageProtocol` | Ark 的 JSON 请求体与 `data[0].b64_json` 解析 |
| `VolcengineImageClient` | `HttpURLConnection` 调 `/images/generations`，不新增依赖 |
| `JpegSize` / `VolcengineSize` | 从 JPEG 头读尺寸，并按 Ark 的像素范围/宽高比约束换算 |
| `RemoteRepairProcessor` | A 检测 → 结论 → 编码 JPEG → 调用 → 解码结果 |
| `ProcessorSelection` | 云端/本地的选择点、provider → 客户端的唯一分派点 |

Ark 侧的关键约束（2026-12-05 实测）：

- `image` 接受 `data:image/jpeg;base64,...` 字符串；
- 必须 `response_format=b64_json`，否则只拿到 24 小时有效的 URL；
- `watermark` 强制为 `false`，否则「AI生成」水印会烧进修复结果；
- `size` 传精确的 `宽x高`，由 `JpegSize` + `VolcengineSize` 按原图比例换算到
  `[921600, 16777216]` 像素、16:1 以内的范围，避免预览被拉伸。

## 验证范围

- 单元测试 35 个：multipart 组装、b64/url 解析、异常响应、配置开关、端点拼接、
  检测结论到提示词的映射、Ark 请求体与响应解析、JPEG 尺寸解析、尺寸换算
- 与现有 App 代码的集成编译通过（Android 桩库）
- **真实接口已跑通**：用 512×512 的合成横带图，经 `VolcengineImageClient` 实际调用，
  返回可用 JPEG，输出按规则放大到 960×960。
- 模型对比（同一张合成图）：`doubao-seedream-5-0-pro-260628` 去带干净；
  `doubao-seedream-5-0-flash-260915` **保留甚至加重了横带**。目前按用户要求禁用 pro、
  改用 flash，因此合成图上没有达到修复效果。

**仍未验证**：真机上的完整链路（A 检测 → 网络 → 解码 → 预览），以及真实投影照片的修复
效果。这一步需要装到手机上用真实照片确认。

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
