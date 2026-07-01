# ASSERT 断言步骤设计文档

## 目标

录制完脚本后，用户点"生成断言"按钮，AI（OCR scanAll）自动识别每个动作步骤操作后的页面文字，弹对话框让用户勾选保留哪些，确认后在步骤列表插入 ASSERT 步骤。回放时 ASSERT 步骤执行 OCR 全扫描并比对期望文字，任意文字缺失则 hard fail 终止回放。

---

## 触发时机

- **生成**：录制完成后，用户手动点"生成断言"按钮（一次性批量生成，不在录制过程中自动插入）
- **回放**：ASSERT 步骤作为普通步骤参与回放序列，不通过立即终止，日志标红

---

## 数据模型

### 前端类型扩展（`types/index.ts`）

```typescript
export type ReplayStepType =
  'TAP_TEXT' | 'TAP_IMAGE' | 'SWIPE' | 'KEY_EVENT' |
  'INPUT_EVENT' | 'WAIT' | 'LONG_PRESS' | 'ASSERT'   // 新增 ASSERT

export interface RecordedStep {
  // ...现有字段不变...
  assertTexts?: string[]   // 新增：ASSERT 步骤的期望文字列表
}
```

`RecordedStepUI`（RecordView.vue 内部类型）新增两个运行时字段：

```typescript
type RecordedStepUI = RecordedStep & {
  _identifying?: boolean
  _beforeImg?:   string
  _afterImg?:    string   // 新增：动作后 600ms 的 canvas 帧（JPEG base64）
}
```

### 数据库（`schema.sql`）

在 `CREATE TABLE replay_steps` 中新增列，并为已存在的数据库加 ALTER：

```sql
-- CREATE TABLE 中新增（在 input_text 之后）：
assert_texts TEXT COMMENT 'ASSERT: JSON 数组，如 ["支付成功","返回首页"]',

-- 存量数据库迁移：
ALTER TABLE replay_steps
  ADD COLUMN IF NOT EXISTS assert_texts TEXT
  COMMENT 'ASSERT: JSON 数组，如 ["支付成功","返回首页"]';
```

ASSERT 步骤在 `replay_steps` 中的字段使用规则：

| 字段 | ASSERT 步骤的值 |
|------|----------------|
| `type` | `"ASSERT"` |
| `assert_texts` | JSON 数组字符串，如 `["支付成功","返回首页"]` |
| `hint_x / hint_y` | `0`（不使用，但需有默认值） |
| `x2 / y2 / duration_ms` | `0 / 0 / 0` |
| 其余字段 | `NULL` |

### 后端实体（`ReplayStep.java`）

```java
@Column(name = "assert_texts", columnDefinition = "TEXT")
private String assertTexts;   // JSON 字符串，ASSERT 步骤专用
```

序列化/反序列化使用 Jackson `ObjectMapper`，存 `List<String>` ↔ JSON 字符串。

### 后端 DTO（`ReplayController.java` 内 `StepDto`）

```java
private List<String> assertTexts;   // 新增字段
```

---

## 录制侧改动（`RecordView.vue`）

### 1. 存储 `_afterImg`

现有 handleGesture 和 identifyAndRecord 中，600ms 后捕获 afterImg 用于 stepLogs。在三处 `setTimeout` 回调里同时写到步骤上：

**SWIPE 分支**（现有 logIdx 的 setTimeout）：
```typescript
setTimeout(() => {
  const after = masterScreenRef.value?.captureFrame() ?? ''
  if (stepLogs.value[logIdx]) {
    stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
  }
  if (recordedSteps.value[stepIdx]) {
    recordedSteps.value[stepIdx]._afterImg = after   // 新增
  }
}, 600)
```

**LONG_PRESS 分支**：同上模式，同时写 `_afterImg`。

**identifyAndRecord()**：同上模式，同时写 `_afterImg`。

三处都需要将 `stepIdx`（`recordedSteps.value.length` 在 push 前的值）保存为局部变量传入 setTimeout 闭包。

### 2. "生成断言"按钮

位置：步骤列表下方，保存栏左侧，与"保存""清空"同行。

显示条件：`recordedSteps.length > 0`（有步骤即显示，不要求录制模式关闭）。

```html
<el-button
  size="small"
  :loading="generatingAssertions"
  :disabled="generatingAssertions"
  @click="openAssertionDialog"
>生成断言</el-button>
```

### 3. 生成断言对话框

**触发流程**：

1. `generatingAssertions.value = true`（按钮显示 loading）
2. `openAssertionDialog()` 收集所有有 `_afterImg` 的非 WAIT、非 ASSERT 步骤（称为"候选步骤"）
3. 对所有候选步骤并行执行 `scanAll(_afterImg)`（`Promise.all`）
4. 过滤：去掉 `y < 0.08` 或 `y > 0.92` 的文字项（状态栏和导航栏区域）
5. 生成 `AssertionCandidate[]`，每条文字默认 `selected: true`
6. `generatingAssertions.value = false`，`assertionDialogVisible.value = true`

**对话框数据结构**：

```typescript
interface AssertionCandidate {
  stepIndex: number           // recordedSteps 中的下标
  stepDesc:  string           // describeStep() 的结果
  afterImg:  string           // 缩略图（直接用 _afterImg）
  texts:     { text: string; selected: boolean }[]
}

const assertionCandidates = ref<AssertionCandidate[]>([])
const assertionDialogVisible = ref(false)
const generatingAssertions = ref(false)
```

**对话框 UI**：

- 滚动区域，每个候选步骤占一组
- 每组：步骤描述（标题）+ afterImg 缩略图（左）+ 文字勾选列表（右）
- 若某步骤 scanAll 返回空（过滤后无文字），显示灰色提示"未检测到文字，跳过"
- 底部：取消 / 确认生成

**确认后的插入逻辑**（`applyAssertions()`）：

按 `stepIndex` 从大到小倒序处理（避免插入后下标偏移）：

```typescript
function applyAssertions() {
  const sorted = [...assertionCandidates.value]
    .filter(c => c.texts.some(t => t.selected))
    .sort((a, b) => b.stepIndex - a.stepIndex)

  for (const candidate of sorted) {
    const selectedTexts = candidate.texts
      .filter(t => t.selected)
      .map(t => t.text)
    const assertStep: RecordedStepUI = {
      type: 'ASSERT',
      hintX: 0,
      hintY: 0,
      assertTexts: selectedTexts,
    }
    recordedSteps.value.splice(candidate.stepIndex + 1, 0, assertStep)
  }
  assertionDialogVisible.value = false
}
```

### 4. ASSERT 步骤渲染

**`describeStep()`**：

```typescript
if (step.type === 'ASSERT')
  return `断言: ${(step.assertTexts ?? []).join(' / ')}`
```

**步骤列表模板**：ASSERT 步骤不显示 toggle 按钮（"坐标"/"OCR"），而是显示 tag 列表：

```html
<template v-if="step.type === 'ASSERT'">
  <el-tag
    v-for="(txt, ti) in step.assertTexts"
    :key="ti"
    size="small"
    type="success"
    closable
    @close="removeAssertText(i, ti)"
    style="margin-right: 4px"
  >{{ txt }}</el-tag>
</template>
<span v-else class="step-desc">{{ describeStep(step) }}</span>
```

**`removeAssertText(stepIdx, textIdx)`**：

```typescript
function removeAssertText(stepIdx: number, textIdx: number) {
  const step = recordedSteps.value[stepIdx]
  if (!step?.assertTexts) return
  step.assertTexts.splice(textIdx, 1)
  if (step.assertTexts.length === 0) {
    recordedSteps.value.splice(stepIdx, 1)
  }
}
```

### 5. 保存时清理运行时字段

```typescript
steps: recordedSteps.value.map(({ _identifying, _beforeImg, _afterImg, ...s }) => ({
  ...
}))
```

---

## 回放侧改动（后端）

### ReplayService.executeStep() 新增 ASSERT case

```java
case "ASSERT" -> {
    String img = screenshot.getBase64Png(udid);
    List<String> found = ocr.scanAll(img)
        .stream()
        .map(OcrProxyService.ScanAllItem::getText)
        .toList();

    List<String> expected = objectMapper.readValue(
        step.getAssertTexts(), new TypeReference<List<String>>() {});

    List<String> missing = expected.stream()
        .filter(t -> found.stream().noneMatch(f -> f.contains(t)))
        .toList();

    if (!missing.isEmpty()) {
        throw new AssertionFailedException(
            "断言失败，未找到: " + String.join(", ", missing));
    }
    // 通过：正常返回，replayAsync 继续下一步
}
```

`AssertionFailedException` 为新建的 unchecked exception，路径：
`sync-api/src/main/java/com/sync/api/service/AssertionFailedException.java`

```java
public class AssertionFailedException extends RuntimeException {
    public AssertionFailedException(String message) { super(message); }
}
```

`replayAsync` 现有的 catch 块捕获所有 Exception，`AssertionFailedException` 会被捕获并将该步骤标为 `error`、终止回放（现有逻辑无需改动）。

### ASSERT 步骤的日志参数

在 `replayAsync` 循环中：

- `actionType`：`"Assert"`
- `params`（通过时）：`"pass: 支付成功, 返回首页"`
- `params`（失败时）：`"FAIL 未找到: 支付成功"`
- ASSERT 步骤**不捕获 beforeImg / afterImg**（节省截图开销，OCR 截图已在 executeStep 内部完成）。在 `replayAsync` 的 before/after 截图块上加条件：`if (!step.getType().equals("ASSERT")) { ... }`

### 步骤日志 timeline 展示

ASSERT 步骤在 timeline 的 `actionType` 显示为 `断言`，params 显示比对结果。现有 timeline 模板无需改动，复用已有的 ok/error 样式。

---

## 文件改动清单

| 文件 | 改动描述 |
|------|----------|
| `sync-frontend/src/types/index.ts` | `ReplayStepType` 加 `ASSERT`；`RecordedStep` 加 `assertTexts?: string[]` |
| `sync-frontend/src/views/RecordView.vue` | 存 `_afterImg`；生成断言按钮；对话框组件逻辑；ASSERT 步骤渲染；tag 删除；保存时清理字段 |
| `sync-api/src/main/resources/schema.sql` | `CREATE TABLE` 加 `assert_texts TEXT`；末尾加 `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` |
| `sync-core/src/main/java/com/sync/core/entity/ReplayStep.java` | 加 `assertTexts` 字段 |
| `sync-api/src/main/java/com/sync/api/controller/ReplayController.java` | `StepDto` 加 `assertTexts: List<String>` |
| `sync-api/src/main/java/com/sync/api/service/ReplayService.java` | `executeStep()` 加 ASSERT case；新建 `AssertionFailedException` |

共 6 个文件。`api/ocr.ts`、`OcrProxyService.java`、`ReplayStepLogService.java` 均不需要改动。
