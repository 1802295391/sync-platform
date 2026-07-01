# ASSERT Step Feature Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add an ASSERT step type: users click "生成断言" after recording, AI OCR-scans each step's after-image, a dialog lets them pick which texts to keep, ASSERT steps are inserted into the list, and replay hard-fails if any expected text is missing.

**Architecture:** 7 tasks in dependency order — frontend types → DB/entity → controller DTO → backend ASSERT execution → RecordView `_afterImg` capture → assertion dialog → ASSERT rendering. Backend stores `assertTexts` as a JSON string in a new `assert_texts TEXT` column; `executeStep()` calls `ocr.scanAll()` and throws `AssertionFailedException` on mismatch; `replayAsync` skips before/after screenshots for ASSERT steps.

**Tech Stack:** TypeScript/Vue 3/Element Plus (frontend), Spring Boot/JPA/Jackson/JUnit 5/Mockito (backend), MySQL 8

---

### Task 1: Frontend types — add ASSERT to ReplayStepType and assertTexts to RecordedStep

**Files:**
- Modify: `sync-frontend/src/types/index.ts:83,85-96`

- [ ] **Step 1: Update `ReplayStepType` (line 83)**

```typescript
export type ReplayStepType = 'TAP_TEXT' | 'TAP_IMAGE' | 'SWIPE' | 'KEY_EVENT' | 'INPUT_EVENT' | 'WAIT' | 'LONG_PRESS' | 'ASSERT'
```

- [ ] **Step 2: Add `assertTexts` field to `RecordedStep` (after `inputText`)**

```typescript
export interface RecordedStep {
  type: ReplayStepType
  textTarget?: string
  imageTpl?: string
  hintX: number
  hintY: number
  x2?: number
  y2?: number
  durationMs?: number
  keyCode?: number
  inputText?: string
  assertTexts?: string[]   // ASSERT step: expected texts
}
```

- [ ] **Step 3: Verify TypeScript compiles**

```bash
cd sync-frontend && npx tsc --noEmit
```

Expected: no errors

- [ ] **Step 4: Commit**

```bash
git add sync-frontend/src/types/index.ts
git commit -m "feat(types): add ASSERT step type and assertTexts field"
```

---

### Task 2: Database schema + entity

**Files:**
- Modify: `sync-api/src/main/resources/schema.sql:58-74`
- Modify: `sync-core/src/main/java/com/sync/core/entity/ReplayStep.java:51`

- [ ] **Step 1: Add `assert_texts` column to `CREATE TABLE replay_steps` and update the type comment**

Replace the entire `CREATE TABLE IF NOT EXISTS replay_steps` block with:

```sql
CREATE TABLE IF NOT EXISTS replay_steps (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    script_id    BIGINT       NOT NULL,
    step_order   INT          NOT NULL COMMENT '步骤顺序，从 0 开始',
    type         VARCHAR(16)  NOT NULL COMMENT 'TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | LONG_PRESS | INPUT_EVENT | ASSERT',
    text_target  VARCHAR(256) COMMENT 'TAP_TEXT: OCR 目标文字',
    image_tpl    MEDIUMTEXT   COMMENT 'TAP_IMAGE: 模板截图 base64（SIFT 匹配用）',
    hint_x       DOUBLE       NOT NULL DEFAULT 0 COMMENT '点击 hint 归一化 x（0~1）',
    hint_y       DOUBLE       NOT NULL DEFAULT 0,
    x2           DOUBLE       NOT NULL DEFAULT 0 COMMENT 'SWIPE 终点 x',
    y2           DOUBLE       NOT NULL DEFAULT 0,
    duration_ms  INT          NOT NULL DEFAULT 300,
    key_code     INT          COMMENT 'KEY_EVENT keyCode',
    input_text   VARCHAR(512) COMMENT 'INPUT_EVENT text',
    assert_texts TEXT         COMMENT 'ASSERT: JSON 数组，如 ["支付成功","返回首页"]',
    INDEX idx_replay_steps_script (script_id),
    FOREIGN KEY (script_id) REFERENCES replay_scripts(id) ON DELETE CASCADE
);
```

- [ ] **Step 2: Add `ALTER TABLE` migration at end of `schema.sql`**

Append at the very end of the file:

```sql
-- Migration: add assert_texts column if not exists (for existing databases)
ALTER TABLE replay_steps
  ADD COLUMN IF NOT EXISTS assert_texts TEXT
  COMMENT 'ASSERT: JSON 数组，如 ["支付成功","返回首页"]';
```

- [ ] **Step 3: Add `assertTexts` field to `ReplayStep.java` (after `inputText`)**

```java
@Column(name = "input_text", length = 512)
private String inputText;

@Column(name = "assert_texts", columnDefinition = "TEXT")
private String assertTexts;   // JSON array string, ASSERT step only
```

- [ ] **Step 4: Apply migration to running database**

```bash
mysql -h 127.0.0.1 -P 3307 -u root -psync123 sync_platform \
  -e "ALTER TABLE replay_steps ADD COLUMN IF NOT EXISTS assert_texts TEXT COMMENT 'ASSERT: JSON 数组';"
```

Expected: Query OK (if column didn't exist) or silent success (if already applied)

- [ ] **Step 5: Verify entity compiles**

```bash
mvn -f sync-core/pom.xml compile -q
```

Expected: BUILD SUCCESS

- [ ] **Step 6: Commit**

```bash
git add sync-api/src/main/resources/schema.sql \
        sync-core/src/main/java/com/sync/core/entity/ReplayStep.java
git commit -m "feat(db): add assert_texts column to replay_steps"
```

---

### Task 3: Controller DTOs — StepDto and ScriptStepDto

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java:121-169`

`StepDto` (for `POST /api/replay/scripts`) receives `List<String>` from the frontend JSON array. `ScriptStepDto` (for `GET /api/replay/scripts/{id}/steps`) passes back the raw JSON string.

- [ ] **Step 1: Add `assertTexts` to `StepDto` (after `inputText`)**

```java
@Data
public static class StepDto {
    private String type;
    private String textTarget;
    private String imageTpl;
    private double hintX;
    private double hintY;
    private double x2;
    private double y2;
    private int    durationMs;
    private Integer keyCode;
    private String inputText;
    private List<String> assertTexts;   // ASSERT step: list of expected texts
}
```

(`import java.util.List;` is already present at line 18.)

- [ ] **Step 2: Add `assertTexts` to `ScriptStepDto` and update `from()`**

```java
@Data
public static class ScriptStepDto {
    private Long    id;
    private int     stepOrder;
    private String  type;
    private String  textTarget;
    private double  hintX;
    private double  hintY;
    private double  x2;
    private double  y2;
    private int     durationMs;
    private Integer keyCode;
    private String  inputText;
    private String  assertTexts;   // raw JSON string

    public static ScriptStepDto from(ReplayStep s) {
        ScriptStepDto d = new ScriptStepDto();
        d.id          = s.getId();
        d.stepOrder   = s.getStepOrder();
        d.type        = s.getType();
        d.textTarget  = s.getTextTarget();
        d.hintX       = s.getHintX();
        d.hintY       = s.getHintY();
        d.x2          = s.getX2();
        d.y2          = s.getY2();
        d.durationMs  = s.getDurationMs();
        d.keyCode     = s.getKeyCode();
        d.inputText   = s.getInputText();
        d.assertTexts = s.getAssertTexts();
        return d;
    }
}
```

- [ ] **Step 3: Compile**

```bash
mvn -f sync-api/pom.xml compile -q
```

Expected: BUILD SUCCESS

- [ ] **Step 4: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/controller/ReplayController.java
git commit -m "feat(api): add assertTexts to StepDto and ScriptStepDto"
```

---

### Task 4: AssertionFailedException + ReplayService ASSERT execution

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/AssertionFailedException.java`
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`
- Test: `sync-api/src/test/java/com/sync/api/service/ReplayServiceAssertTest.java`

- [ ] **Step 1: Write failing tests**

Create `sync-api/src/test/java/com/sync/api/service/ReplayServiceAssertTest.java`:

```java
package com.sync.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.core.entity.ReplayStep;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ReplayStepRepository;
import com.sync.core.service.DeviceService;
import com.sync.core.service.OcrProxyService;
import com.sync.core.service.ScreenshotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ReplayServiceAssertTest {

    @Mock ReplayScriptRepository scriptRepo;
    @Mock ReplayStepRepository   stepRepo;
    @Mock AdbCommandExecutor     adb;
    @Mock OcrProxyService        ocr;
    @Mock ScreenshotService      screenshot;
    @Mock DeviceService          deviceService;
    @Mock ReplayStepLogService   stepLogService;
    @Mock ImageTempStore         imageTempStore;

    ReplayService service;
    final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = new ReplayService(scriptRepo, stepRepo, adb, ocr, screenshot,
                deviceService, stepLogService, imageTempStore, objectMapper);
    }

    @Test
    void executeStep_assert_passWhenAllTextsPresent() throws Exception {
        ReplayStep step = assertStep("[\"支付成功\",\"返回首页\"]");
        when(screenshot.getBase64Png("udid1")).thenReturn("b64");
        when(ocr.scanAll("b64")).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("支付成功", 0.5, 0.3),
                new OcrProxyService.ScanAllItem("返回首页", 0.5, 0.8)
        ));
        assertDoesNotThrow(() -> service.executeStep(step, "udid1", 1080, 1920, ""));
    }

    @Test
    void executeStep_assert_throwsWhenTextMissing() {
        ReplayStep step = assertStep("[\"支付成功\",\"未知文字\"]");
        when(screenshot.getBase64Png("udid1")).thenReturn("b64");
        when(ocr.scanAll("b64")).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("支付成功", 0.5, 0.3)
        ));
        AssertionFailedException ex = assertThrows(AssertionFailedException.class,
                () -> service.executeStep(step, "udid1", 1080, 1920, ""));
        assertTrue(ex.getMessage().contains("未知文字"));
    }

    @Test
    void executeStep_assert_partialContainMatch() throws Exception {
        // "确认" should match OCR text "确认下单"
        ReplayStep step = assertStep("[\"确认\"]");
        when(screenshot.getBase64Png("udid1")).thenReturn("b64");
        when(ocr.scanAll("b64")).thenReturn(List.of(
                new OcrProxyService.ScanAllItem("确认下单", 0.5, 0.5)
        ));
        assertDoesNotThrow(() -> service.executeStep(step, "udid1", 1080, 1920, ""));
    }

    private ReplayStep assertStep(String assertTextsJson) {
        ReplayStep s = new ReplayStep();
        s.setType("ASSERT");
        s.setHintX(0); s.setHintY(0);
        s.setAssertTexts(assertTextsJson);
        return s;
    }
}
```

- [ ] **Step 2: Run tests — verify they fail**

```bash
mvn -f sync-api/pom.xml test -Dtest=ReplayServiceAssertTest -q 2>&1 | tail -20
```

Expected: compilation error (AssertionFailedException not found, executeStep not accessible)

- [ ] **Step 3: Create `AssertionFailedException.java`**

Create `sync-api/src/main/java/com/sync/api/service/AssertionFailedException.java`:

```java
package com.sync.api.service;

public class AssertionFailedException extends RuntimeException {
    public AssertionFailedException(String message) {
        super(message);
    }
}
```

- [ ] **Step 4a: Add imports to `ReplayService.java`**

Add after the existing imports at the top of `ReplayService.java`:

```java
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
```

- [ ] **Step 4b: Add `objectMapper` field to `ReplayService.java`**

In `ReplayService.java`, the final fields are managed by `@RequiredArgsConstructor`. Add after `imageTempStore`:

```java
private final ImageTempStore         imageTempStore;
private final ObjectMapper           objectMapper;
```

- [ ] **Step 4c: Serialize `assertTexts` in `createScript()` in `ReplayService.java`**

In `createScript()`, after `step.setInputText(dto.getInputText());`, add:

```java
if (dto.getAssertTexts() != null) {
    try {
        step.setAssertTexts(objectMapper.writeValueAsString(dto.getAssertTexts()));
    } catch (Exception e) {
        log.warn("[Replay] Failed to serialize assertTexts: {}", e.getMessage());
    }
}
```

- [ ] **Step 4d: Change `executeStep` to package-private (drop `private`) in `ReplayService.java`**

```java
void executeStep(ReplayStep step, String udid, int screenW, int screenH,
                 String preCapture) throws Exception {
```

- [ ] **Step 4e: Add ASSERT case to `executeStep` switch (before `default`)**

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
    log.info("[Replay] ASSERT passed: {}", String.join(", ", expected));
}
```

- [ ] **Step 4f: Add `isAssert` flag and skip screenshots for ASSERT in `replayAsync`**

In `replayAsync`, change:

```java
boolean isWait    = "WAIT".equals(step.getType());
```

to:

```java
boolean isWait   = "WAIT".equals(step.getType());
boolean isAssert = "ASSERT".equals(step.getType());
```

Then change both screenshot blocks to also skip on `isAssert`:

```java
// Before screenshot block — change condition:
if (!isWait && !isAssert) {
    try {
        rawBefore = screenshot.getBase64Png(targetUdid);
        beforeImg = ImageUtils.resizeToThumbnail(rawBefore);
        imageTempStore.store(runId, i, "before", rawBefore);
    } catch (Exception e) {
        log.warn("[Replay] before-screenshot failed at step {}: {}", i, e.getMessage());
    }
}
```

```java
// After screenshot + settle block — change condition:
if (!isWait && !isAssert) {
    try {
        Thread.sleep(600);
        String rawAfter = screenshot.getBase64Png(targetUdid);
        afterImg = ImageUtils.resizeToThumbnail(rawAfter);
        imageTempStore.store(runId, i, "after", rawAfter);
        Thread.sleep(200);
    } catch (InterruptedException ie) {
        Thread.currentThread().interrupt();
        runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                "error", total, i, "interrupted"));
        stepLogService.pushDone(runId);
        return;
    } catch (Exception e) {
        log.warn("[Replay] after-screenshot failed at step {}: {}", i, e.getMessage());
    }
}
```

- [ ] **Step 4g: Add ASSERT to `mapActionType`**

```java
private static String mapActionType(String type) {
    return switch (type) {
        case "TAP_TEXT", "TAP_IMAGE" -> "Click";
        case "SWIPE"                 -> "Swipe";
        case "WAIT"                  -> "Wait";
        case "KEY_EVENT"             -> "Key";
        case "LONG_PRESS"            -> "LongPress";
        case "INPUT_EVENT"           -> "Text";
        case "ASSERT"                -> "Assert";
        default                      -> type;
    };
}
```

- [ ] **Step 4h: Add ASSERT to `buildParams`**

```java
private static String buildParams(ReplayStep step) {
    return switch (step.getType()) {
        case "TAP_TEXT"    -> "text:" + step.getTextTarget();
        case "TAP_IMAGE"   -> "image_template";
        case "SWIPE"       -> String.format("(%.0f%%,%.0f%%)→(%.0f%%,%.0f%%)",
                step.getHintX() * 100, step.getHintY() * 100,
                step.getX2()    * 100, step.getY2()    * 100);
        case "WAIT"        -> "ms:" + step.getDurationMs();
        case "KEY_EVENT"   -> "keycode:" + step.getKeyCode();
        case "LONG_PRESS"  -> String.format("(%.0f%%,%.0f%%) %dms",
                step.getHintX() * 100, step.getHintY() * 100, step.getDurationMs());
        case "INPUT_EVENT" -> "text:" + step.getInputText();
        case "ASSERT"      -> "assert: " + (step.getAssertTexts() != null ? step.getAssertTexts() : "");
        default            -> "";
    };
}
```

- [ ] **Step 5: Run tests — verify they pass**

```bash
mvn -f sync-api/pom.xml test -Dtest=ReplayServiceAssertTest -q
```

Expected: Tests run: 3, Failures: 0, Errors: 0

- [ ] **Step 6: Run all backend tests**

```bash
mvn -f sync-api/pom.xml test -q
```

Expected: BUILD SUCCESS

- [ ] **Step 7: Commit**

```bash
git add sync-api/src/main/java/com/sync/api/service/AssertionFailedException.java \
        sync-api/src/main/java/com/sync/api/service/ReplayService.java \
        sync-api/src/test/java/com/sync/api/service/ReplayServiceAssertTest.java
git commit -m "feat(replay): ASSERT step execution — OCR validation, hard fail on missing text"
```

---

### Task 5: RecordView — store `_afterImg` on recorded steps

**Files:**
- Modify: `sync-frontend/src/views/RecordView.vue:297,382-406,407-431,459-464`

`_afterImg` is a runtime-only field (never sent to backend) that stores the canvas frame 600ms after each action. It is the source image for assertion generation.

- [ ] **Step 1: Add `_afterImg` to `RecordedStepUI` type (line 297)**

Change:
```typescript
type RecordedStepUI = RecordedStep & { _identifying?: boolean; _beforeImg?: string }
```
to:
```typescript
type RecordedStepUI = RecordedStep & { _identifying?: boolean; _beforeImg?: string; _afterImg?: string }
```

- [ ] **Step 2: Capture `stepIdx` and write `_afterImg` in the SWIPE branch**

The SWIPE branch starts at `if (dist > SWIPE_THRESHOLD)`. Insert `const stepIdx = recordedSteps.value.length` **before** the push, and add the `recordedSteps` write inside the existing `setTimeout`:

```typescript
  if (dist > SWIPE_THRESHOLD) {
    maybeInsertWait()
    const stepIdx = recordedSteps.value.length         // capture before push
    recordedSteps.value.push({
      type: 'SWIPE', hintX: touchDownX, hintY: touchDownY,
      x2: event.x, y2: event.y, durationMs: 300,
    })
    const logIdx = stepLogs.value.length
    pushRecordLog({
      stepIdx:    logIdx,
      actionType: 'Swipe',
      params:     `(${pct(touchDownX)},${pct(touchDownY)})→(${pct(event.x)},${pct(event.y)})`,
      status:     'ok',
      durationMs: 300,
      executedAt: new Date().toLocaleTimeString(),
      beforeImg:  recordBeforeImg,
      afterImg:   '',
      source:     'record',
      _afterPending: true,
    })
    setTimeout(() => {
      const after = masterScreenRef.value?.captureFrame() ?? ''
      if (stepLogs.value[logIdx]) {
        stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
      }
      if (recordedSteps.value[stepIdx]) {
        recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _afterImg: after }
      }
    }, 600)
```

- [ ] **Step 3: Same change for LONG_PRESS branch**

The LONG_PRESS branch starts at `} else if (holdDuration >= LONG_PRESS_THRESHOLD_MS`. Apply the identical pattern:

```typescript
  } else if (holdDuration >= LONG_PRESS_THRESHOLD_MS && dist < LONG_PRESS_MAX_DIST) {
    maybeInsertWait()
    const stepIdx = recordedSteps.value.length         // capture before push
    recordedSteps.value.push({
      type: 'LONG_PRESS', hintX: event.x, hintY: event.y, durationMs: holdDuration,
    })
    const logIdx = stepLogs.value.length
    pushRecordLog({
      stepIdx:    logIdx,
      actionType: 'LongPress',
      params:     `(${pct(event.x)},${pct(event.y)}) ${holdDuration}ms`,
      status:     'ok',
      durationMs: holdDuration,
      executedAt: new Date().toLocaleTimeString(),
      beforeImg:  recordBeforeImg,
      afterImg:   '',
      source:     'record',
      _afterPending: true,
    })
    setTimeout(() => {
      const after = masterScreenRef.value?.captureFrame() ?? ''
      if (stepLogs.value[logIdx]) {
        stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
      }
      if (recordedSteps.value[stepIdx]) {
        recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _afterImg: after }
      }
    }, 600)
```

- [ ] **Step 4: Add `_afterImg` write to `identifyAndRecord`'s setTimeout**

`identifyAndRecord` already has `const stepIdx = recordedSteps.value.length` on its first line (line 439). Find its `setTimeout` (currently lines 459-464) and extend it:

```typescript
  setTimeout(() => {
    const after = masterScreenRef.value?.captureFrame() ?? ''
    if (stepLogs.value[logIdx]) {
      stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
    }
    if (recordedSteps.value[stepIdx]) {
      recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _afterImg: after }
    }
  }, 600)
```

- [ ] **Step 5: Verify TypeScript compiles**

```bash
cd sync-frontend && npx tsc --noEmit
```

Expected: no errors

- [ ] **Step 6: Commit**

```bash
git add sync-frontend/src/views/RecordView.vue
git commit -m "feat(record): capture _afterImg on recorded steps for assertion generation"
```

---

### Task 6: RecordView — "生成断言" button and assertion dialog

**Files:**
- Modify: `sync-frontend/src/views/RecordView.vue`

- [ ] **Step 1: Add `scanAll` import**

Change line 266:
```typescript
import { nearestText } from '../api/ocr'
```
to:
```typescript
import { nearestText, scanAll } from '../api/ocr'
```

- [ ] **Step 2: Add `AssertionCandidate` interface and reactive state**

After `const WAIT_THRESHOLD_MS = 3000` (around line 310), add:

```typescript
// ── Assertion generation ───────────────────────────────────────────────────

interface AssertionCandidate {
  stepIndex: number
  stepDesc:  string
  afterImg:  string
  texts:     { text: string; selected: boolean }[]
}

const assertionCandidates    = ref<AssertionCandidate[]>([])
const assertionDialogVisible = ref(false)
const generatingAssertions   = ref(false)
```

- [ ] **Step 3: Add `openAssertionDialog()` function after `clearSteps()`**

```typescript
async function openAssertionDialog() {
  generatingAssertions.value = true
  try {
    const eligible = recordedSteps.value
      .map((step, idx) => ({ step, idx }))
      .filter(({ step }) => !!step._afterImg && step.type !== 'WAIT' && step.type !== 'ASSERT')

    const results = await Promise.all(
      eligible.map(({ step }) => scanAll(step._afterImg!).catch(() => ({ items: [] })))
    )

    const candidates: AssertionCandidate[] = eligible.map(({ step, idx }, i) => ({
      stepIndex: idx,
      stepDesc:  describeStep(step),
      afterImg:  step._afterImg!,
      texts:     results[i].items
        .filter(item => item.y >= 0.08 && item.y <= 0.92)
        .map(item => ({ text: item.text, selected: true })),
    }))

    assertionCandidates.value    = candidates
    assertionDialogVisible.value = true
  } finally {
    generatingAssertions.value = false
  }
}
```

- [ ] **Step 4: Add `applyAssertions()` function immediately after `openAssertionDialog`**

```typescript
function applyAssertions() {
  const sorted = [...assertionCandidates.value]
    .filter(c => c.texts.some(t => t.selected))
    .sort((a, b) => b.stepIndex - a.stepIndex)   // reverse order to preserve indices

  for (const candidate of sorted) {
    const selectedTexts = candidate.texts
      .filter(t => t.selected)
      .map(t => t.text)
    const assertStep: RecordedStepUI = {
      type:        'ASSERT',
      hintX:       0,
      hintY:       0,
      assertTexts: selectedTexts,
    }
    recordedSteps.value.splice(candidate.stepIndex + 1, 0, assertStep)
  }
  assertionDialogVisible.value = false
}
```

- [ ] **Step 5: Add "生成断言" button to the save-bar template**

Replace the existing `<div v-if="recordedSteps.length > 0" class="save-bar">` block:

```html
<div v-if="recordedSteps.length > 0" class="save-bar">
  <el-button
    size="small"
    :loading="generatingAssertions"
    :disabled="generatingAssertions"
    @click="openAssertionDialog"
  >生成断言</el-button>
  <el-input
    v-model="saveScriptName"
    placeholder="脚本名称"
    size="small"
    style="flex: 1"
  />
  <el-button
    type="primary" size="small"
    :loading="savingScript"
    :disabled="!saveScriptName || !selectedUdid"
    @click="handleSave"
  >保存</el-button>
  <el-button size="small" @click="clearSteps">清空</el-button>
</div>
```

- [ ] **Step 6: Add assertion dialog to template (after the existing image zoom dialog)**

After the closing `</el-dialog>` of the image zoom dialog, add:

```html
<!-- ── Assertion generation dialog ───────────────────────────── -->
<el-dialog
  v-model="assertionDialogVisible"
  title="生成断言"
  width="min(92vw, 680px)"
  :close-on-click-modal="false"
>
  <div style="max-height: 60vh; overflow-y: auto; padding-right: 4px">
    <div
      v-for="(candidate, ci) in assertionCandidates"
      :key="ci"
      style="margin-bottom: 20px"
    >
      <div style="font-weight: 600; margin-bottom: 8px; color: #303133">
        步骤 {{ candidate.stepIndex + 1 }}: {{ candidate.stepDesc }}
      </div>
      <div style="display: flex; gap: 12px; align-items: flex-start">
        <img
          :src="`data:image/jpeg;base64,${candidate.afterImg}`"
          style="width: 100px; flex-shrink: 0; border-radius: 4px; border: 1px solid #dcdfe6"
        />
        <div v-if="candidate.texts.length > 0" style="flex: 1">
          <el-checkbox
            v-for="(item, ti) in candidate.texts"
            :key="ti"
            v-model="item.selected"
            style="display: block; margin-bottom: 4px"
          >{{ item.text }}</el-checkbox>
        </div>
        <div v-else style="flex: 1; color: #909399; font-size: 13px; padding-top: 4px">
          未检测到文字，跳过
        </div>
      </div>
    </div>
    <div
      v-if="assertionCandidates.length === 0"
      style="text-align: center; color: #909399; padding: 20px"
    >
      没有可生成断言的步骤（需要步骤有操作后截图）
    </div>
  </div>
  <template #footer>
    <el-button @click="assertionDialogVisible = false">取消</el-button>
    <el-button type="primary" @click="applyAssertions">确认生成</el-button>
  </template>
</el-dialog>
```

- [ ] **Step 7: Verify TypeScript compiles**

```bash
cd sync-frontend && npx tsc --noEmit
```

Expected: no errors

- [ ] **Step 8: Commit**

```bash
git add sync-frontend/src/views/RecordView.vue
git commit -m "feat(record): add 生成断言 button and assertion generation dialog"
```

---

### Task 7: RecordView — ASSERT step rendering + removeAssertText + describeStep + handleSave cleanup

**Files:**
- Modify: `sync-frontend/src/views/RecordView.vue`

- [ ] **Step 1: Update `describeStep` to handle ASSERT (add before the existing first line)**

```typescript
function describeStep(step: RecordedStep): string {
  if (step.type === 'ASSERT')     return `断言: ${(step.assertTexts ?? []).join(' / ')}`
  if (step.type === 'TAP_TEXT')   return `点击 "${step.textTarget}"`
  if (step.type === 'SWIPE') {
    if (step.x2 === step.hintX && step.y2 === step.hintY)
      return `点击坐标 (${pct(step.hintX)}, ${pct(step.hintY)})`
    return `滑动 (${pct(step.hintX)},${pct(step.hintY)}) → (${pct(step.x2!)},${pct(step.y2!)})`
  }
  if (step.type === 'LONG_PRESS') return `长按 (${pct(step.hintX)}, ${pct(step.hintY)}) ${step.durationMs}ms`
  if (step.type === 'WAIT')        return `等待 ${((step.durationMs ?? 0) / 1000).toFixed(1)}s`
  if (step.type === 'KEY_EVENT')   return `按键 ${step.keyCode}`
  if (step.type === 'INPUT_EVENT') return `输入 "${step.inputText}"`
  return step.type
}
```

- [ ] **Step 2: Add `removeAssertText` function after `describeStep`**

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

- [ ] **Step 3: Update the step-item template to render ASSERT steps as tag lists**

Replace the entire inner content of the `v-for="(step, i) in recordedSteps"` div. The new version adds `'danger'` tag color for ASSERT steps and uses `<template v-if/v-else>` to split ASSERT rendering from the rest:

```html
<div
  v-for="(step, i) in recordedSteps"
  :key="i"
  class="step-item"
  :class="{ 'step-identifying': step._identifying }"
>
  <el-tag
    size="small"
    :type="step.type === 'TAP_TEXT' ? 'primary'
         : step.type === 'SWIPE'    ? 'warning'
         : step.type === 'WAIT'     ? 'success'
         : step.type === 'ASSERT'   ? 'danger' : 'info'"
    style="min-width: 28px; text-align: center"
  >{{ i + 1 }}</el-tag>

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
  <template v-else>
    <span class="step-desc">{{ describeStep(step) }}</span>
    <span v-if="step._identifying" class="step-ocr-hint">识别中…</span>
    <el-tooltip
      v-else-if="step.type === 'TAP_TEXT'"
      content="改为坐标点击"
      placement="top"
    >
      <button class="step-toggle-btn" @click="toggleStepType(i)">坐标</button>
    </el-tooltip>
    <el-tooltip
      v-else-if="step.type === 'SWIPE' && step.x2 === step.hintX && step.y2 === step.hintY"
      content="改为文字识别点击"
      placement="top"
    >
      <button class="step-toggle-btn" @click="toggleStepType(i)">OCR</button>
    </el-tooltip>
  </template>
</div>
```

- [ ] **Step 4: Update `handleSave` to strip `_afterImg` and include `assertTexts`**

In `handleSave`, change the destructuring in the `.map()` call:

```typescript
steps: recordedSteps.value.map(({ _identifying, _beforeImg, _afterImg, ...s }) => ({
  type:        s.type,
  textTarget:  s.textTarget,
  imageTpl:    s.imageTpl,
  hintX:       s.hintX,
  hintY:       s.hintY,
  x2:          s.x2 ?? s.hintX,
  y2:          s.y2 ?? s.hintY,
  durationMs:  s.durationMs ?? 300,
  keyCode:     s.keyCode,
  inputText:   s.inputText,
  assertTexts: s.assertTexts,
})),
```

- [ ] **Step 5: Verify TypeScript compiles**

```bash
cd sync-frontend && npx tsc --noEmit
```

Expected: no errors

- [ ] **Step 6: Run frontend tests**

```bash
cd sync-frontend && npm test -- --run
```

Expected: all existing tests pass

- [ ] **Step 7: Build frontend**

```bash
cd sync-frontend && npm run build 2>&1 | tail -10
```

Expected: `✓ built in` (zero errors)

- [ ] **Step 8: Commit**

```bash
git add sync-frontend/src/views/RecordView.vue
git commit -m "feat(record): ASSERT step rendering — closable tags, describeStep, save cleanup"
```

---

## End-to-end manual test checklist

After all tasks are complete, restart services and verify:

1. **Record a script**: open RecordView, select device, enable recording, perform 3-4 taps
2. **"生成断言" button appears**: visible as soon as there are recorded steps
3. **Open dialog**: click "生成断言", button shows loading spinner while OCR runs, dialog opens with step thumbnails and text checkboxes
4. **Checkboxes work**: uncheck some texts, confirm — ASSERT steps appear inline after their source steps
5. **ASSERT step rendering**: red-bordered index tag, green closable text tags; closing the last tag removes the ASSERT step entirely
6. **Save**: save script — verify via `mysql ... SELECT type, assert_texts FROM replay_steps WHERE type='ASSERT'` that JSON is stored correctly
7. **Replay pass**: run the saved script on the same device at the same screen state — ASSERT steps show "Assert / ok" in the timeline
8. **Replay fail**: navigate the device to a different screen before replaying — ASSERT step shows "Assert / error" and replay stops
