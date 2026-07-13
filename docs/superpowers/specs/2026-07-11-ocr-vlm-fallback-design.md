# OCR 失败后 VLM 定位降级设计

## 1. 背景与目标

`sync-platform` 的 `TAP_TEXT` 回放步骤当前依次执行局部严格、全图宽松、全图保底三档 OCR。三档均未命中时抛出 `OcrTextNotFoundException`，本轮回放终止，随后进入已有失败诊断旁路。

本功能在三档 OCR 均失败后增加可插拔 VLM 语义定位降级。第一版没有真实 VLM 服务，因此实现稳定的 Provider 接口、Mock Provider、结果安全校验、自动点击接入和测试。未来接入真实模型时只替换 Provider，不改变回放主链路。

## 2. 范围

### 2.1 本期范围

- 仅支持 `TAP_TEXT`。
- OCR 三档均失败后最多调用一次 VLM。
- VLM 高置信度且通过全部安全校验时允许自动点击。
- Provider、请求和响应均可插拔、可扩展。
- Mock Provider 支持按目标文字配置确定性响应。
- VLM 失败保持原有 `OcrTextNotFoundException` 语义和失败诊断链路。
- 日志记录降级来源、置信度、坐标和拒绝原因，但不记录截图 Base64。
- 请求模型预留 OCR 候选框、前后步骤和页面知识。

### 2.2 非本期范围

- 不接入真实厂商 VLM 服务。
- 不覆盖 `TAP_IMAGE`、`ASSERT`、滑动、输入或多步规划。
- 不实现点击后的 VLM 语义验证。
- 不修改回放步骤数据库结构。
- 不自动固化或改写录制脚本。
- 不建设向量数据库或完整 Wiki 系统。

## 3. 方案选择

采用独立 `VlmLocator` 降级组件：保留现有 OCR 三档逻辑，只在最终失败点调用 VLM。

未采用的方案：

- 暂不将 OCR、模板和 VLM 全部重构为统一 `ElementLocator` 策略链，避免第一版扩大改动面。
- 不复用 `DiagnosisProvider`。定位发生在动作执行前，诊断发生在最终失败后，两者职责和安全要求不同。

## 4. 总体架构

```text
ReplayService.executeStep(TAP_TEXT)
    │
    ├─ OCR strict
    ├─ OCR loose
    ├─ OCR widest
    │
    └─ 全部失败
          ↓
       VlmLocator
          ├─ 组装 VlmLocateRequest
          ├─ 调用 VlmProvider
          │     └─ MockVlmProvider（第一版）
          ├─ 校验 VlmLocateResult
          └─ 返回安全定位结果或拒绝原因
                    │
           ┌────────┴────────┐
           │                 │
       安全通过            拒绝/异常
           │                 │
       ADB 自动点击      抛原 OCR 异常
           │                 │
       写 debugLog       进入现有诊断链路
```

职责边界：

- `VlmProvider`：根据请求产生候选定位结果，不执行设备操作。
- `MockVlmProvider`：按配置产生确定性结果；未配置目标默认 `notFound`。
- `VlmLocator`：调用 Provider、执行安全校验、生成可供回放使用的结果。
- `ReplayService`：仍是唯一触发 ADB 点击的组件。
- `DiagnosisService`：保持最终失败后的旁路诊断职责，不参与本次定位。

## 5. 数据模型

### 5.1 VlmLocateRequest

```java
public record VlmLocateRequest(
    String actionType,
    String targetText,
    String instruction,
    String screenshotBase64,
    ScreenInfo screen,
    Point recordedHint,
    List<OcrCandidate> ocrCandidates,
    StepContext stepContext,
    PageKnowledge pageKnowledge
) {}
```

第一版实际填充：动作类型、目标文字、基础指令、当前原始截图、屏幕信息和录制 hint。扩展字段分别传空列表或 `null`。

约束：

- 截图使用完整分辨率 Base64，不使用日志缩略图。
- 坐标统一为 `[0, 1]` 归一化坐标。
- `instruction` 第一版固定生成：`点击文字为「{targetText}」的可交互控件`。

### 5.2 扩展字段

`OcrCandidate` 预留文字、OCR 置信度和归一化 bbox。后续 OCR 服务在失败响应中返回弱候选时直接填充，无需修改 Provider 方法签名。

`StepContext` 预留前一步、当前步和后一步的类型及描述。后续由回放循环的完整步骤列表和当前索引构造；上下文只帮助定位，不授权 VLM 执行其他步骤。

`PageKnowledge` 预留页面标识、页面特征、目标元素语义和危险元素。后续可从轻量 YAML/JSON 页面知识文件加载；旧脚本没有页面标识时保持为空。

### 5.3 VlmLocateResult

```java
public record VlmLocateResult(
    boolean found,
    String matchedText,
    BoundingBox boundingBox,
    Point clickPoint,
    double confidence,
    String reasonCode,
    String provider
) {}
```

`found=false` 是正常业务结果。Provider 异常与非法结果由 `VlmLocator` 转换成拒绝，不向回放主链路传播 Provider 异常。

### 5.4 StepExecutionContext

为避免继续扩张 `executeStep` 参数，新增执行上下文，包含设备、屏幕、截图、前后步骤和 debug log。第一版可以在接入点构造；前后步骤暂为空。

## 6. 执行流程

1. `TAP_TEXT` 按现状执行三档 OCR。
2. 任一 OCR 成功时直接点击，绝不调用 VLM。
3. 三档均失败后检查 `vlm.locator.enabled`。
4. 未启用时按现状抛出 `OcrTextNotFoundException`。
5. 已启用时确保取得最新完整截图。VLM 不依赖 `saveScreenshots` 开关。
6. 构造 `VlmLocateRequest` 并调用 `VlmLocator`，最多一次。
7. 结果通过全部安全门控后，由 `ReplayService` 调用现有 ADB 点击。
8. 结果被拒绝、未找到或 Provider 异常时，记录拒绝原因并抛出原 OCR 异常。
9. 最终异常继续进入已有截图保存和 `DiagnosisService` 旁路。

## 7. 安全门控

自动点击必须同时满足：

- `found=true`。
- `confidence >= 0.85`。
- bbox 与点击坐标均为有限数字并位于 `[0, 1]`。
- `left < right` 且 `top < bottom`。
- 点击点在 bbox 内。
- bbox 面积不超过屏幕面积的 `0.35`。
- 点击点不位于顶部 `0.03` 和底部 `0.04` 的系统危险区域。
- 点击点与录制 hint 的欧氏距离不超过 `0.35`。
- `matchedText` 非空时，与目标文字相同或互为包含关系。

任一门控失败均禁止点击。拒绝原因使用稳定 reason code，便于测试和后续统计。

第一版不做点击后语义验证，因为当前步骤没有可靠的预期页面数据。后续填充 `StepContext.next` 与页面知识后，再引入 `ActionVerifier`。

## 8. 配置与 Mock

```yaml
vlm:
  locator:
    enabled: false
    provider: mock
    confidence-threshold: 0.85
    max-hint-distance: 0.35
    max-bbox-area-ratio: 0.35
    top-unsafe-ratio: 0.03
    bottom-unsafe-ratio: 0.04
    mock:
      responses: {}
```

默认关闭功能，防止升级后意外启用自动点击。Mock 未配置目标时默认返回 `notFound`。

开发环境可配置：

```yaml
vlm:
  locator:
    enabled: true
    provider: mock
    mock:
      responses:
        确认:
          found: true
          matched-text: 确认
          confidence: 0.92
          bbox: [0.70, 0.80, 0.94, 0.90]
          click-point: [0.82, 0.85]
```

真实 Provider 后续通过相同 `VlmProvider.locate(VlmLocateRequest)` 接口接入。

## 9. 错误处理与日志

- VLM 未启用：记录功能关闭，保留原异常。
- `notFound`：记录 Provider 和 reason code，保留原异常。
- 低置信度或安全校验失败：记录具体拒绝原因，保留原异常。
- Provider 抛异常：捕获并记录摘要，保留原异常。
- 不在任何日志中输出截图 Base64、完整请求或密钥。
- VLM 成功日志记录 Provider、置信度、bbox、点击坐标和 `VLM_FALLBACK` 来源。

## 10. 测试策略

遵循 TDD，先增加失败测试，再写最小实现。

### 10.1 VlmLocator 单元测试

- 高置信有效结果通过。
- `notFound` 拒绝。
- 低置信度拒绝。
- NaN、Infinity、越界坐标拒绝。
- 非法 bbox 拒绝。
- 点击点不在 bbox 内拒绝。
- bbox 面积过大拒绝。
- 点击点位于顶部或底部危险区域拒绝。
- 与 hint 距离过远拒绝。
- `matchedText` 明显不符拒绝。
- Provider 异常转为拒绝。

### 10.2 ReplayService 集成单元测试

- OCR 任一档成功时不调用 VLM。
- OCR 全失败且 VLM 关闭时抛原异常。
- OCR 全失败且 Mock 返回有效结果时点击 VLM 坐标。
- VLM `notFound`、低置信度或非法结果时不点击并抛原异常。
- VLM 成功和失败均产生预期 debug log，且日志不包含 Base64。

### 10.3 回归验证

- 运行已有 `ReplayServiceTapRetryTest`，确保 OCR 三档行为不变。
- 运行新增 VLM 测试。
- 运行 `sync-api` 相关测试集；环境允许时运行 Maven 模块测试。

## 11. 预计文件变更

新增领域模型与接口：

```text
sync-core/src/main/java/com/sync/core/vlm/VlmProvider.java
sync-core/src/main/java/com/sync/core/vlm/VlmLocateRequest.java
sync-core/src/main/java/com/sync/core/vlm/VlmLocateResult.java
sync-core/src/main/java/com/sync/core/vlm/OcrCandidate.java
sync-core/src/main/java/com/sync/core/vlm/StepContext.java
sync-core/src/main/java/com/sync/core/vlm/PageKnowledge.java
```

新增 API 层组件与测试：

```text
sync-api/src/main/java/com/sync/api/config/VlmLocatorProperties.java
sync-api/src/main/java/com/sync/api/service/VlmLocator.java
sync-api/src/main/java/com/sync/api/service/MockVlmProvider.java
sync-api/src/main/java/com/sync/api/service/StepExecutionContext.java
sync-api/src/test/java/com/sync/api/service/VlmLocatorTest.java
sync-api/src/test/java/com/sync/api/service/ReplayServiceVlmFallbackTest.java
```

修改：

```text
sync-api/src/main/java/com/sync/api/service/ReplayService.java
sync-api/src/main/resources/application.yml
```

## 12. 验收标准

- 未启用 VLM 时，现有 OCR 回放行为完全不变。
- OCR 三档均失败且 Mock 返回安全结果时，自动点击 Mock 坐标并将步骤视为成功。
- 任一安全条件不满足时绝不点击。
- Provider 失败不改变原有回放失败异常和诊断链路。
- Mock 未配置目标时绝不点击。
- 新增与现有相关测试通过。
- 代码中不硬编码真实厂商、API Key 或模型名称。
