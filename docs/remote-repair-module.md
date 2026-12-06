# 云端修复模块（初赛临时方案）

2026-12-05，分支 `feature/remote-repair`。

## 定位

初赛期间把整张照片交给外部视觉模型修复。整个模块放在
`app/src/main/java/com/example/lightrhythm/remote/`，只通过 `PhotoProcessor` 边界与其余
代码相连；**不读取 A 的检测结果，也不调用 B 的修复算法**。后续换回时删掉这个包、改回一行即可。

## 与 A 的检测的关系

```
界面展示：照片 → PhotoDetectionPipeline → A 的 BandingResult（只用于显示）
云端修复：照片 → 压缩 JPEG → 视觉模型 → 修复预览（与 A 无关）
```

两条管线互不影响。A 的检测在 `PhotoViewModel` 里独立运行并展示给用户；云端修复不看它的
任何结论，提示词里也没有「检测结果」这一行（2026-12-06 按要求移除）。

- A 的行序列（`rowResidual`、`candidateRowOffsets` 等）从不发给模型。
- 每次点修复都会发起一次云端请求，无论 A 怎么判断，每次都计费。

## 开关方式

默认关闭。只有在 `local.properties`（已在 `.gitignore` 中）填了接口地址和密钥时才启用。
初赛当前使用 **火山方舟（Volcengine Ark）**：

```properties
remoteRepairProvider=volcengine
remoteRepairBaseUrl=https://ark.cn-beijing.volces.com/api/v3
remoteRepairApiKey=你的密钥
remoteRepairModel=doubao-seedream-5-0-pro-260628
```

`app/build.gradle.kts` 把这四项写进 `BuildConfig`，运行时不读取文件。
地址或密钥任一为空 → 模块保持关闭，App 行为与之前完全一致；
`remoteRepairProvider` 留空按 `openai` 处理。

| provider | 请求形状 |
| --- | --- |
| `volcengine` | `POST {baseUrl}/images/generations`，JSON，`image` 传 `data:image/jpeg;base64,...` |
| `qwen` | `POST {baseUrl}/api/v1/services/aigc/multimodal-generation/generation`，`input.messages` 里放 image + text，`prompt_extend=true`（关掉模型几乎不修），`size` 按原图比例；返回图片 URL，客户端再下载 |
| `openai`（默认） | `POST {baseUrl}/images/edits`，multipart |

## CI 发布包临时带 key

`.github/workflows/android.yml` 在 **main 推送**时（PR 不执行）读取以下配置写入构建机的
`local.properties`：

| 名称 | 类型 | 说明 |
| --- | --- | --- |
| `REMOTE_REPAIR_API_KEY` | Secret | 必填；不配置则只构建本地算法版 |
| `REMOTE_REPAIR_PROVIDER` | Variable | 可选，`volcengine`（默认）或 `qwen` |
| `REMOTE_REPAIR_BASE_URL` | Variable | 可选，按 provider 取默认值 |
| `REMOTE_REPAIR_MODEL` | Variable | 可选；`qwen` 默认 `qwen-image-3.0-pro`，`volcengine` 默认 `doubao-seedream-5-0-pro-260628` |

配置入口：仓库 Settings → Secrets and variables → Actions。

**安全警告**：发布出来的 APK 是公开可下载的，key 会打进 `BuildConfig`，任何人都能反编译
取出。只应使用单独申请的低额度 key，演示结束后立即轮换或删除。

切换点只有一处，`PhotoViewModel`：

```kotlin
private val pipeline = PhotoProcessingPipeline(selectPhotoProcessor())
```

`selectPhotoProcessor()` 在 `remote/ProcessorSelection.kt`。

## 结构

| 文件 | 职责 |
| --- | --- |
| `RemoteRepairConfig` | 配置与开关判断；中文提示词 = 明确的「图片修复任务」+ 内容保持规则 |
| `RemoteRepairClient` | 可替换的接口边界，只接收图片和强度 |
| `ImageApiJson` | 窄 JSON 转义/取字段，两个协议共用，不引入 JSON 依赖 |
| `OpenAiImageEditProtocol` | multipart 组装、响应解析（纯 Kotlin，可单测） |
| `OpenAiCompatibleClient` | `HttpURLConnection` 调 `/images/edits`，不新增依赖 |
| `VolcengineImageProtocol` | Ark 的 JSON 请求体与 `data[0].b64_json` 解析 |
| `VolcengineImageClient` | `HttpURLConnection` 调 `/images/generations`，不新增依赖 |
| `JpegSize` / `VolcengineSize` | 从 JPEG 头读尺寸，并按 Ark 的像素范围/宽高比约束换算 |
| `RemoteRepairProcessor` | A 检测 → 结论 → 编码 JPEG → 调用 → 解码结果 |
| `ProcessorSelection` | 云端/本地的选择点、provider → 客户端的唯一分派点 |

## 提示词为什么这样写

2026-12-06 按用户给定文本实现，针对性解决「模型不修、只识别或轻微重绘」：

> 这是一张需要修复的照片。请直接输出修复后的图片，画面中存在拍摄屏幕或 LED 时产生的
> 水平频闪横纹，画面中存在拍摄屏幕或 LED 时产生的水平频闪横纹，请彻底修复它们

- **第一句就声明这是修复任务**：不这样写，豆包容易退化成看图或轻量重绘，横纹原样保留。
- **用中文**。豆包是中文原生模型，中文指令的遵从度高于英文。
- **不再提修复强度和「保持不变」**：旧提示词里的 `Strength: subtle` 和「必须完全不变」
  会暗示模型少改，反而保住横纹。代价是模型对画面内容的保护变弱，若出现文字/边缘被改，
  需要把内容保持规则加回来。
- **不拼入 A 的检测结论**：提示词是固定文本，模型自己看图判断（2026-12-06 调整）。
- 用户给定文本中有一句重复，按原文保留，用于强调。

Ark 侧的关键约束（2026-12-05 实测）：

- `image` 接受 `data:image/jpeg;base64,...` 字符串；
- 必须 `response_format=b64_json`，否则只拿到 24 小时有效的 URL；
- `watermark` 强制为 `false`，否则「AI生成」水印会烧进修复结果；
- `size` 传精确的 `宽x高`，由 `JpegSize` + `VolcengineSize` 按原图比例换算，避免预览被拉伸。
  像素上限按模型取：Seedream 5.5 为 8,294,400，5.0 Pro 为 16,777,216，5.0 Flash 约 4,624,220，
  下限统一 921,600。

## 验证范围

- 单元测试 36 个：multipart 组装、b64/url 解析、异常响应、配置开关、端点拼接、
  提示词自检、Ark 请求体与响应解析、Qwen 请求体与图片 URL 解析、JPEG 尺寸解析、
  Ark/Qwen 尺寸换算
- 与现有 App 代码的集成编译通过（Android 桩库）
- **真实接口已跑通**：用 512×512 的合成横带图，经 `VolcengineImageClient` 实际调用
  `doubao-seedream-5-0-pro-260628`，返回可用 JPEG，横带被去除、矩形与圆形位置不变，
  输出按规则放大到 960×960。
- 模型对比（同一张合成图）：`doubao-seedream-5-0-flash-260915` 保留了横带甚至更明显，
  pro 能去除。因此最终选用 pro；flash 只能作为更便宜的备选，需先验证修复效果。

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
