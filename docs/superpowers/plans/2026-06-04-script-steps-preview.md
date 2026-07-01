# Script Steps Preview Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a "查看步骤" button to each script row in the replay section of RecordView, opening a dialog that previews the full step chain without triggering replay or device operations.

**Architecture:** A new `GET /api/replay/scripts/{scriptId}/steps` endpoint in `ReplayController` calls `ReplayService.listSteps()` and maps results to a lightweight `ScriptStepDto` (excludes the potentially huge `imageTpl` field). The frontend fetches steps on button click, stores them in a ref, and renders them in an `el-dialog` reusing the existing timeline chain CSS classes. The script `el-select` dropdown is replaced with an `el-table` that has a "查看步骤" button per row and supports row-click selection.

**Tech Stack:** Spring Boot `@GetMapping`, Lombok `@Data`, Vue 3 `el-table` + `el-dialog`, Element Plus, existing `timeline-*` CSS classes.

---

## File Map

| File | Action | Purpose |
|------|--------|---------|
| `sync-api/src/main/java/com/sync/api/service/ReplayService.java` | Modify | Add `listSteps(Long scriptId)` method |
| `sync-api/src/main/java/com/sync/api/controller/ReplayController.java` | Modify | Add `ScriptStepDto` inner class + `GET /scripts/{scriptId}/steps` endpoint |
| `sync-frontend/src/types/index.ts` | Modify | Add `ScriptStep` interface |
| `sync-frontend/src/api/replay.ts` | Modify | Add `getScriptSteps()` function |
| `sync-frontend/src/views/RecordView.vue` | Modify | Replace script `el-select` with `el-table`; add preview dialog |

---

## Task 1: Backend — `listSteps` + `ScriptStepDto` + endpoint

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`
- Modify: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`

- [ ] **Step 1: Add `listSteps` method to `ReplayService`**

Find the `deleteScript` method (around line 82) and add immediately after the closing `}`:

Old:
```java
    public void deleteScript(Long scriptId) {
        stepRepo.deleteByScriptId(scriptId);
        scriptRepo.deleteById(scriptId);
        log.info("[Replay] Deleted script id={}", scriptId);
    }

    // ── Replay execution
```

New:
```java
    public void deleteScript(Long scriptId) {
        stepRepo.deleteByScriptId(scriptId);
        scriptRepo.deleteById(scriptId);
        log.info("[Replay] Deleted script id={}", scriptId);
    }

    public List<ReplayStep> listSteps(Long scriptId) {
        return stepRepo.findByScriptIdOrderByStepOrder(scriptId);
    }

    // ── Replay execution
```

(`ReplayStep` is already imported in `ReplayService`.)

- [ ] **Step 2: Add `ReplayStep` import to `ReplayController`**

Open `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`.

Find:
```java
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ReplayStepLog;
```

Replace with:
```java
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ReplayStep;
import com.sync.core.entity.ReplayStepLog;
```

- [ ] **Step 3: Add `ScriptStepDto` inner class to `ReplayController`**

Find the `// ── DTOs ──` comment block and add `ScriptStepDto` after `ReplayRequest`:

Old:
```java
    @Data
    public static class ReplayRequest {
        private String targetUdid;
    }
}
```

New:
```java
    @Data
    public static class ReplayRequest {
        private String targetUdid;
    }

    /** Lightweight step projection — excludes imageTpl to avoid huge payloads. */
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

        public static ScriptStepDto from(ReplayStep s) {
            ScriptStepDto d = new ScriptStepDto();
            d.id         = s.getId();
            d.stepOrder  = s.getStepOrder();
            d.type       = s.getType();
            d.textTarget = s.getTextTarget();
            d.hintX      = s.getHintX();
            d.hintY      = s.getHintY();
            d.x2         = s.getX2();
            d.y2         = s.getY2();
            d.durationMs = s.getDurationMs();
            d.keyCode    = s.getKeyCode();
            d.inputText  = s.getInputText();
            return d;
        }
    }
}
```

- [ ] **Step 4: Add the endpoint to `ReplayController`**

Find `getRunLogs` and insert the new endpoint after it (before the `// ── DTOs` line):

Old:
```java
    @GetMapping("/run/{runId}/logs")
    public List<ReplayStepLog> getRunLogs(@PathVariable String runId) {
        return stepLogService.getLogs(runId);
    }

    /**
     * Returns the original full-resolution PNG for one step screenshot.
```

New:
```java
    @GetMapping("/run/{runId}/logs")
    public List<ReplayStepLog> getRunLogs(@PathVariable String runId) {
        return stepLogService.getLogs(runId);
    }

    /** Returns all steps for a script without executing them. */
    @GetMapping("/scripts/{scriptId}/steps")
    public List<ScriptStepDto> getScriptSteps(@PathVariable Long scriptId) {
        return replayService.listSteps(scriptId).stream()
                .map(ScriptStepDto::from)
                .toList();
    }

    /**
     * Returns the original full-resolution PNG for one step screenshot.
```

- [ ] **Step 5: Full backend build**

```bash
cd /Users/mt/sync-platform && mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am 2>&1 | grep -E "BUILD SUCCESS|BUILD FAILURE" | head -3
```

Expected: `[INFO] BUILD SUCCESS`

- [ ] **Step 6: Restart sync-api**

```bash
pkill -f "spring-boot:run" 2>/dev/null; sleep 2
nohup mvn -f /Users/mt/sync-platform/sync-api/pom.xml spring-boot:run > /tmp/sync-api.log 2>&1 &
sleep 14 && grep -E "Started|ERROR" /tmp/sync-api.log | tail -3
```

Expected: `Started SyncApiApplication in N seconds`

- [ ] **Step 7: Smoke-test the new endpoint**

```bash
# Real script IDs (list first)
curl -s "http://localhost:8080/api/replay/scripts" | python3 -m json.tool | head -10

# Fetch steps for script id=1 (adjust if needed)
curl -s "http://localhost:8080/api/replay/scripts/1/steps" | python3 -m json.tool | head -30

# Non-existent script → must return 200 []
curl -s "http://localhost:8080/api/replay/scripts/9999/steps"
```

Expected for script 1: JSON array with step objects containing `type`, `hintX`, `hintY`, etc. (no `imageTpl` field).
Expected for 9999: `[]`

- [ ] **Step 8: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/ReplayService.java
git add sync-api/src/main/java/com/sync/api/controller/ReplayController.java
git commit -m "feat: add GET /scripts/{scriptId}/steps endpoint"
```

---

## Task 2: Frontend types + API client

**Files:**
- Modify: `sync-frontend/src/types/index.ts`
- Modify: `sync-frontend/src/api/replay.ts`

- [ ] **Step 1: Add `ScriptStep` interface to `types/index.ts`**

Find the end of the file (after `ReplayRunStatus`):

Old (last lines of file):
```ts
export interface ReplayRunStatus {
  runId: string
  scriptId: number
  targetUdid: string
  status: 'running' | 'done' | 'error'
  totalSteps: number
  currentStep: number   // 0-based; -1 = not started
  currentStepDesc: string
}
```

New:
```ts
export interface ReplayRunStatus {
  runId: string
  scriptId: number
  targetUdid: string
  status: 'running' | 'done' | 'error'
  totalSteps: number
  currentStep: number   // 0-based; -1 = not started
  currentStepDesc: string
}

/** Backend ReplayStep projection — imageTpl excluded by the DTO. */
export interface ScriptStep {
  id:          number
  stepOrder:   number
  type:        ReplayStepType
  textTarget?: string
  hintX:       number
  hintY:       number
  x2:          number
  y2:          number
  durationMs:  number
  keyCode?:    number
  inputText?:  string
}
```

- [ ] **Step 2: Add `ScriptStep` to import in `replay.ts` and add `getScriptSteps`**

Open `sync-frontend/src/api/replay.ts`.

Old first line:
```ts
import http from './http'
import type { ReplayScript, CreateScriptRequest, ReplayRunStatus } from '../types'
```

New:
```ts
import http from './http'
import type { ReplayScript, CreateScriptRequest, ReplayRunStatus, ScriptStep } from '../types'
```

Then append at the end of the file:
```ts

export const getScriptSteps = (scriptId: number): Promise<ScriptStep[]> =>
  http.get<ScriptStep[]>(`/replay/scripts/${scriptId}/steps`).then(r => r.data)
```

- [ ] **Step 3: TypeScript check**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit 2>&1
```

Expected: no output (zero errors).

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/types/index.ts
git add sync-frontend/src/api/replay.ts
git commit -m "feat: add ScriptStep type and getScriptSteps API client"
```

---

## Task 3: RecordView.vue — table + preview dialog

**Files:**
- Modify: `sync-frontend/src/views/RecordView.vue`

Eight targeted edits: 2 template, 3 script imports/state, 2 functions, 1 CSS.

- [ ] **Step 1: Update type import line (add `ScriptStep`)**

Old:
```ts
import type { Device, RecordedStep, ReplayScript } from '../types'
```

New:
```ts
import type { Device, RecordedStep, ReplayScript, ScriptStep } from '../types'
```

- [ ] **Step 2: Update API import line (add `getScriptSteps`)**

Old:
```ts
import { listScripts, createScript, startReplay, getStepImage } from '../api/replay'
```

New:
```ts
import { listScripts, createScript, startReplay, getStepImage, getScriptSteps } from '../api/replay'
```

- [ ] **Step 3: Replace `el-select` (scripts dropdown) with `el-table`**

Old:
```html
            <el-select v-model="replayScriptId" placeholder="选择脚本"
                       style="width: 100%; margin-bottom: 8px">
              <el-option
                v-for="s in scripts" :key="s.id"
                :label="`${s.name} (${s.deviceUdid.slice(-8)})`"
                :value="s.id"
              />
            </el-select>
```

New:
```html
            <div v-if="scripts.length === 0" class="empty-hint" style="margin-bottom: 8px">
              暂无脚本，录制后保存可生成脚本
            </div>
            <el-table
              v-else
              :data="scripts"
              size="small"
              :max-height="160"
              highlight-current-row
              style="width: 100%; margin-bottom: 8px"
              @current-change="(row: ReplayScript | null) => replayScriptId = row?.id ?? null"
            >
              <el-table-column prop="name" label="脚本名称" show-overflow-tooltip />
              <el-table-column label="操作" width="80" align="right">
                <template #default="{ row }">
                  <el-button
                    size="small" text type="primary"
                    @click.stop="openStepsPreview(row.id)"
                  >查看步骤</el-button>
                </template>
              </el-table-column>
            </el-table>
```

- [ ] **Step 4: Add steps preview dialog to template**

Find the image zoom dialog comment and insert the steps preview dialog before it:

Old:
```html
    <!-- ── Image zoom dialog ──────────────────────────────────────── -->
```

New:
```html
    <!-- ── Steps preview dialog ─────────────────────────────────── -->
    <el-dialog
      v-model="stepsPreviewVisible"
      title="脚本步骤预览"
      width="min(90vw, 500px)"
      :show-close="true"
      @closed="stepsPreviewSteps = []"
    >
      <div class="preview-body">
        <el-icon v-if="stepsPreviewLoading" class="dialog-loading"><Loading /></el-icon>
        <div v-else-if="stepsPreviewSteps.length === 0" class="empty-hint">暂无步骤数据</div>
        <div v-else class="timeline">
          <div
            v-for="(step, i) in stepsPreviewSteps"
            :key="step.id"
            class="timeline-entry"
          >
            <div class="timeline-left">
              <div class="timeline-dot preview" />
              <div v-if="i < stepsPreviewSteps.length - 1" class="timeline-line" />
            </div>
            <div class="timeline-card">
              <div class="timeline-card-header">
                <span class="timeline-seq">#{{ i + 1 }}</span>
                <span class="timeline-action">{{ mapActionType(step.type) }}</span>
              </div>
              <div class="timeline-step-info">
                <span class="timeline-params">{{ describeStep(step) }}</span>
              </div>
            </div>
          </div>
        </div>
      </div>
    </el-dialog>

    <!-- ── Image zoom dialog ──────────────────────────────────────── -->
```

- [ ] **Step 5: Add preview state refs**

Find:
```ts
const activeTab            = ref('control')
```

Replace with:
```ts
const activeTab            = ref('control')

const stepsPreviewVisible = ref(false)
const stepsPreviewLoading = ref(false)
const stepsPreviewSteps   = ref<ScriptStep[]>([])
```

- [ ] **Step 6: Add `openStepsPreview` function**

Find:
```ts
async function loadScripts() {
  loadingScripts.value = true
  try { scripts.value = await listScripts() }
  finally { loadingScripts.value = false }
}
```

Replace with:
```ts
async function loadScripts() {
  loadingScripts.value = true
  try { scripts.value = await listScripts() }
  finally { loadingScripts.value = false }
}

async function openStepsPreview(scriptId: number) {
  stepsPreviewVisible.value = true
  stepsPreviewLoading.value = true
  stepsPreviewSteps.value   = []
  try {
    stepsPreviewSteps.value = await getScriptSteps(scriptId)
  } catch {
    ElMessage.error('加载步骤失败')
    stepsPreviewVisible.value = false
  } finally {
    stepsPreviewLoading.value = false
  }
}
```

- [ ] **Step 7: Add `mapActionType` helper**

Find:
```ts
function pct(v: number) { return `${(v * 100).toFixed(0)}%` }
```

Replace with:
```ts
function pct(v: number) { return `${(v * 100).toFixed(0)}%` }

function mapActionType(type: string): string {
  const map: Record<string, string> = {
    TAP_TEXT: 'Click', TAP_IMAGE: 'Click', SWIPE: 'Swipe',
    WAIT: 'Wait', KEY_EVENT: 'Key', INPUT_EVENT: 'Text',
  }
  return map[type] ?? type
}
```

- [ ] **Step 8: Add CSS rules**

Find the last CSS block (end of `@keyframes spin`):
```css
@keyframes spin {
  from { transform: rotate(0deg); }
  to   { transform: rotate(360deg); }
}
</style>
```

Replace with:
```css
@keyframes spin {
  from { transform: rotate(0deg); }
  to   { transform: rotate(360deg); }
}

/* ── Steps preview dialog ── */
.timeline-dot.preview { background: #a78bfa; }
.preview-body {
  max-height: 60vh;
  overflow-y: auto;
  padding: 4px 0;
}
</style>
```

- [ ] **Step 9: TypeScript check**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit 2>&1
```

Expected: no output (zero errors).

- [ ] **Step 10: Manual verification**

1. Open http://localhost:5173/record
2. Navigate to "录制 & 回放" tab → "回放" section
3. Verify the script selector is now a compact table (if scripts exist) with a "查看步骤" button per row
4. Click a row → row highlights blue and "开始回放" button activates
5. Click "查看步骤" on a row → dialog opens with title "脚本步骤预览"
6. Each step shows: `#1`, action type (e.g. Click / Swipe / Wait), params (e.g. `点击 "登录"`)
7. Steps connected by vertical timeline chain (purple dots + grey lines)
8. Close dialog → `stepsPreviewSteps` cleared, dialog closes cleanly

- [ ] **Step 11: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/RecordView.vue
git commit -m "feat: replace script select with table; add steps preview dialog"
```

---

## Self-Review

### Spec coverage
- [x] 操作栏新增【查看步骤】按钮 → `el-table` per-row "查看步骤" button in Task 3 Step 3
- [x] 点击弹窗预览整套脚本步骤 → `el-dialog` in Task 3 Step 4 + `openStepsPreview()` in Step 6
- [x] 复用录制页时间轴链式布局 → reuses `.timeline`, `.timeline-entry`, `.timeline-left`, `.timeline-dot`, `.timeline-line`, `.timeline-card`, `.timeline-card-header`, `.timeline-seq`, `.timeline-action`, `.timeline-step-info`, `.timeline-params` CSS classes
- [x] 展示序号、动作类型、参数 → `#{{ i+1 }}` + `mapActionType(step.type)` + `describeStep(step)` in the dialog template
- [x] GET /scripts/{scriptId}/steps 后端接口 → Task 1 Step 4
- [x] 根据脚本ID查询静态步骤数据 → `ReplayService.listSteps()` calls existing `findByScriptIdOrderByStepOrder()`
- [x] 不启动回放、不执行设备操作 → endpoint is read-only GET, no async tasks

### Placeholder scan
No TBDs or incomplete sections.

### Type consistency
- `ScriptStep` defined in `types/index.ts` (Task 2 Step 1), imported in `replay.ts` (Task 2 Step 2), imported in `RecordView.vue` (Task 3 Step 1), used as `ref<ScriptStep[]>` (Task 3 Step 5) and in `openStepsPreview` return type (Task 3 Step 6) ✓
- `getScriptSteps(scriptId: number): Promise<ScriptStep[]>` — defined Task 2 Step 2, imported Task 3 Step 2, called Task 3 Step 6 ✓
- `describeStep(step: RecordedStep)` accepts `ScriptStep` — TypeScript structural typing: `ScriptStep` has all fields of `RecordedStep` (`type`, `textTarget?`, `hintX`, `hintY`, `x2` (non-optional, compatible), `y2`, `durationMs`, `keyCode?`, `inputText?`) ✓
- `stepsPreviewSteps.value = []` in `@closed` handler matches `ref<ScriptStep[]>([])` ✓
