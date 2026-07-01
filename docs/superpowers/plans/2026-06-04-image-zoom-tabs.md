# Image Zoom & Tab Layout Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add click-to-enlarge HD screenshots to the replay timeline, and reorganize RecordView's right panel into two tabs: [录制 & 回放] + [步骤日志].

**Architecture:** Backend stores original (pre-resize) screenshot bytes in an in-memory `ImageTempStore` with 15-minute TTL and a `@Scheduled` eviction job. A new `GET /run/{runId}/step/{stepIdx}/image?side=before|after` endpoint returns raw PNG bytes. The frontend opens an `el-dialog` on thumbnail click; recording-mode clicks use the canvas frame already in memory (no server fetch), replay-mode clicks fetch from the new endpoint and display via blob URL.

**Tech Stack:** Spring Boot `@Scheduled`, Java `ConcurrentHashMap`, Vue 3 `el-tabs` + `el-dialog`, `URL.createObjectURL`.

---

## File Map

| File | Action | Purpose |
|------|--------|---------|
| `sync-api/src/main/java/com/sync/api/service/ImageTempStore.java` | Create | In-memory store for original screenshots with 15-min TTL eviction |
| `sync-api/src/main/java/com/sync/api/service/ReplayService.java` | Modify | Store original before/after images in `ImageTempStore` alongside thumbnail generation |
| `sync-api/src/main/java/com/sync/api/controller/ReplayController.java` | Modify | Add `GET /run/{runId}/step/{stepIdx}/image` endpoint |
| `sync-frontend/src/api/replay.ts` | Modify | Add `getStepImage()` returning a blob URL |
| `sync-frontend/src/views/RecordView.vue` | Modify | Tab layout, image zoom dialog, click handlers on thumbnails |

---

## Task 1: Create `ImageTempStore.java`

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/ImageTempStore.java`

Note: `@EnableScheduling` is already present in `SyncApiApplication.java` — no changes needed there.

- [ ] **Step 1: Create `ImageTempStore.java`**

```java
package com.sync.api.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class ImageTempStore {

    private static final long TTL_MS = 15 * 60 * 1000L; // 15 minutes

    private record TempEntry(byte[] data, long storedAtMs) {}

    private final Map<String, TempEntry> store = new ConcurrentHashMap<>();

    /** key = "runId:stepIdx:side"  (side = "before" or "after") */
    private static String key(String runId, int stepIdx, String side) {
        return runId + ":" + stepIdx + ":" + side;
    }

    /**
     * Stores original screenshot bytes decoded from the base64 PNG string
     * returned by ScreenshotService.getBase64Png().
     */
    public void store(String runId, int stepIdx, String side, String base64Png) {
        if (base64Png == null || base64Png.isEmpty()) return;
        try {
            byte[] bytes = Base64.getDecoder().decode(base64Png);
            store.put(key(runId, stepIdx, side), new TempEntry(bytes, System.currentTimeMillis()));
        } catch (Exception e) {
            log.warn("[ImageTempStore] Failed to store runId={} step={} side={}: {}",
                     runId, stepIdx, side, e.getMessage());
        }
    }

    /**
     * Returns the raw PNG bytes for the requested screenshot, or empty if
     * the entry has expired or was never stored.
     */
    public Optional<byte[]> get(String runId, int stepIdx, String side) {
        TempEntry entry = store.get(key(runId, stepIdx, side));
        if (entry == null) return Optional.empty();
        if (System.currentTimeMillis() - entry.storedAtMs() > TTL_MS) {
            store.remove(key(runId, stepIdx, side));
            return Optional.empty();
        }
        return Optional.of(entry.data());
    }

    /** Removes all entries older than TTL_MS. Runs every 60 seconds. */
    @Scheduled(fixedDelay = 60_000)
    public void evict() {
        long cutoff = System.currentTimeMillis() - TTL_MS;
        int[] removed = {0};
        store.entrySet().removeIf(e -> {
            if (e.getValue().storedAtMs() < cutoff) { removed[0]++; return true; }
            return false;
        });
        if (removed[0] > 0) {
            log.info("[ImageTempStore] Evicted {} expired entries", removed[0]);
        }
    }
}
```

- [ ] **Step 2: Build sync-api**

```bash
cd /Users/mt/sync-platform && mvn compile -pl sync-api -am 2>&1 | grep -E "BUILD SUCCESS|BUILD FAILURE|ERROR" | head -5
```

Expected: `[INFO] BUILD SUCCESS`

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/ImageTempStore.java
git commit -m "feat: add ImageTempStore with 15-min TTL eviction"
```

---

## Task 2: Wire `ImageTempStore` into `ReplayService`

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`

Two targeted edits in the replay loop. The `rawBefore` variable already exists (line ~128); `rawAfter` does not yet exist — the current code calls `screenshot.getBase64Png()` inline inside `ImageUtils.resizeToThumbnail(...)`.

- [ ] **Step 1: Add `imageTempStore` field**

In `ReplayService.java`, add one field after `stepLogService` (around line 34):

Old:
```java
    private final ReplayStepLogService   stepLogService;
```

New:
```java
    private final ReplayStepLogService   stepLogService;
    private final ImageTempStore         imageTempStore;
```

(`@RequiredArgsConstructor` injects it automatically.)

- [ ] **Step 2: Store before-image original**

Find (around line 130):
```java
                    rawBefore = screenshot.getBase64Png(targetUdid);
                    beforeImg = ImageUtils.resizeToThumbnail(rawBefore);
```

Replace with:
```java
                    rawBefore = screenshot.getBase64Png(targetUdid);
                    beforeImg = ImageUtils.resizeToThumbnail(rawBefore);
                    imageTempStore.store(runId, i, "before", rawBefore);
```

- [ ] **Step 3: Capture and store after-image original**

Find (around line 156):
```java
                    Thread.sleep(600);
                    afterImg = ImageUtils.resizeToThumbnail(screenshot.getBase64Png(targetUdid));
                    Thread.sleep(200); // total settle = 800ms
```

Replace with:
```java
                    Thread.sleep(600);
                    String rawAfter = screenshot.getBase64Png(targetUdid);
                    afterImg = ImageUtils.resizeToThumbnail(rawAfter);
                    imageTempStore.store(runId, i, "after", rawAfter);
                    Thread.sleep(200); // total settle = 800ms
```

- [ ] **Step 4: Build sync-api**

```bash
cd /Users/mt/sync-platform && mvn compile -pl sync-api -am 2>&1 | grep -E "BUILD SUCCESS|BUILD FAILURE|ERROR" | head -5
```

Expected: `[INFO] BUILD SUCCESS`

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/ReplayService.java
git commit -m "feat: store original screenshots in ImageTempStore during replay"
```

---

## Task 3: Add image endpoint to `ReplayController` + rebuild backend

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`

- [ ] **Step 1: Add import and field**

Add to imports:
```java
import com.sync.api.service.ImageTempStore;
```

Add field after `stepLogService`:
```java
    private final ImageTempStore       imageTempStore;
```

- [ ] **Step 2: Add the endpoint**

Add after `getRunLogs` (around line 80):

```java
    /**
     * Returns the original full-resolution PNG for one step screenshot.
     * Stored temporarily in memory for 15 minutes; returns 404 after expiry.
     *
     * @param side "before" or "after"
     */
    @GetMapping(value = "/run/{runId}/step/{stepIdx}/image",
                produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> getStepImage(
            @PathVariable String runId,
            @PathVariable int    stepIdx,
            @RequestParam(defaultValue = "before") String side) {
        return imageTempStore.get(runId, stepIdx, side)
                .map(bytes -> ResponseEntity.ok()
                        .contentType(MediaType.IMAGE_PNG)
                        .body(bytes))
                .orElse(ResponseEntity.notFound().build());
    }
```

- [ ] **Step 3: Full backend build**

```bash
cd /Users/mt/sync-platform && mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am 2>&1 | grep -E "BUILD SUCCESS|BUILD FAILURE" | head -3
```

Expected: `[INFO] BUILD SUCCESS`

- [ ] **Step 4: Restart sync-api**

```bash
pkill -f "spring-boot:run" 2>/dev/null
sleep 2
nohup mvn -f /Users/mt/sync-platform/sync-api/pom.xml spring-boot:run > /tmp/sync-api.log 2>&1 &
sleep 14 && grep -E "Started|ERROR" /tmp/sync-api.log | tail -3
```

Expected: `Started SyncApiApplication in N seconds`

- [ ] **Step 5: Smoke-test the new endpoint**

```bash
# fake IDs → must return 404, not 500
curl -s -o /dev/null -w "%{http_code}" \
  "http://localhost:8080/api/replay/run/fake-id/step/0/image?side=before"
```

Expected: `404`

- [ ] **Step 6: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/controller/ReplayController.java
git commit -m "feat: add GET /run/{runId}/step/{stepIdx}/image endpoint"
```

---

## Task 4: Add `getStepImage` to `sync-frontend/src/api/replay.ts`

**Files:**
- Modify: `sync-frontend/src/api/replay.ts`

- [ ] **Step 1: Append `getStepImage` to the file**

Current end of file (line 19):
```ts
export const getRunStatus = (runId: string): Promise<ReplayRunStatus> =>
  http.get<ReplayRunStatus>(`/replay/run/${runId}`).then(r => r.data)
```

New content (append after existing exports):
```ts
/**
 * Fetches the original full-resolution PNG for one step screenshot.
 * Returns an object URL suitable for use as <img src>.
 * Caller is responsible for calling URL.revokeObjectURL() when done.
 */
export const getStepImage = (
  runId: string,
  stepIdx: number,
  side: 'before' | 'after',
): Promise<string> =>
  http
    .get(`/replay/run/${runId}/step/${stepIdx}/image`, {
      params: { side },
      responseType: 'blob',
    })
    .then(r => URL.createObjectURL(r.data))
```

- [ ] **Step 2: TypeScript check**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit 2>&1
```

Expected: no output (zero errors).

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/api/replay.ts
git commit -m "feat: add getStepImage API client returning blob URL"
```

---

## Task 5: Update `RecordView.vue` — tabs + image zoom dialog

**Files:**
- Modify: `sync-frontend/src/views/RecordView.vue`

Replace the file entirely. Key changes vs. current version:
- Right panel wrapped in `<el-tabs v-model="activeTab">`
- Tab 1 (`control`): 录制 section + divider + 回放 section
- Tab 2 (`log`): 步骤日志 section; label shows a pulsing dot badge while replay is running
- `<el-dialog>` for image zoom appended at the end of `<template>`
- Thumbnail `<img>` tags get `class="timeline-shot clickable"` + `@click="openImage(entry, 'before|after')"`
- New state: `activeTab`, `currentRunId`, `dialogVisible`, `dialogLoading`, `dialogImgSrc`
- `handleReplay` sets `currentRunId.value = runId` and `activeTab.value = 'log'`
- `openImage(entry, side)`: recording-mode → use base64 directly; replay-mode → `getStepImage()`
- `onDialogClose`: revokes blob URL via `URL.revokeObjectURL`

- [ ] **Step 1: Replace `RecordView.vue`**

Full new content:

```vue
<template>
  <div class="record-view">
    <!-- ── Left: Stream Panel ─────────────────────────────────────── -->
    <div class="stream-panel">
      <div class="device-select-bar">
        <el-select v-model="selectedUdid" placeholder="选择设备" style="flex: 1">
          <el-option
            v-for="d in onlineDevices"
            :key="d.udid"
            :label="`${d.brand} ${d.model} (${d.udid.slice(-8)})`"
            :value="d.udid"
          />
        </el-select>
        <el-tag v-if="selectedDevice" type="info" size="small">
          {{ selectedDevice.resolutionW }}×{{ selectedDevice.resolutionH }}
        </el-tag>
      </div>

      <div class="canvas-area">
        <MasterScreen
          v-if="selectedUdid"
          :key="selectedUdid"
          :udid="selectedUdid"
          :device="selectedDevice"
          ref="masterScreenRef"
          @gesture="handleGesture"
        />
        <el-empty v-else description="请选择设备" style="margin-top: 80px" />
      </div>
    </div>

    <!-- ── Right: Tabs Panel ──────────────────────────────────────── -->
    <div class="control-panel">
      <el-tabs v-model="activeTab" class="control-tabs">

        <!-- Tab 1: 录制 & 回放 -->
        <el-tab-pane label="录制 & 回放" name="control">

          <!-- Recording section -->
          <div class="section">
            <div class="section-header">
              <span class="section-title">录制</span>
              <el-switch
                v-model="recordMode"
                active-text="录制中"
                inactive-text="停止"
                @change="onRecordModeChange"
              />
            </div>

            <div class="steps-list">
              <div v-if="recordedSteps.length === 0" class="empty-hint">
                在左侧设备画面操作，步骤将显示在这里
              </div>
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
                       : step.type === 'WAIT'     ? 'success' : 'info'"
                  style="min-width: 28px; text-align: center"
                >{{ i + 1 }}</el-tag>
                <span class="step-desc">{{ describeStep(step) }}</span>
                <span v-if="step._identifying" class="step-ocr-hint">识别中…</span>
              </div>
            </div>

            <div v-if="recordedSteps.length > 0" class="save-bar">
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
          </div>

          <el-divider style="margin: 12px 0" />

          <!-- Replay config section -->
          <div class="section">
            <div class="section-header">
              <span class="section-title">回放</span>
              <el-button size="small" @click="loadScripts" :loading="loadingScripts">刷新</el-button>
            </div>

            <el-select v-model="replayScriptId" placeholder="选择脚本"
                       style="width: 100%; margin-bottom: 8px">
              <el-option
                v-for="s in scripts" :key="s.id"
                :label="`${s.name} (${s.deviceUdid.slice(-8)})`"
                :value="s.id"
              />
            </el-select>

            <el-select v-model="replayTargetUdid" placeholder="目标设备"
                       style="width: 100%; margin-bottom: 8px">
              <el-option
                v-for="d in onlineDevices" :key="d.udid"
                :label="`${d.brand} ${d.model}`"
                :value="d.udid"
              />
            </el-select>

            <el-button
              type="primary"
              :disabled="!replayScriptId || !replayTargetUdid || replayRunning"
              :loading="replayRunning"
              style="width: 100%"
              @click="handleReplay"
            >开始回放</el-button>
          </div>
        </el-tab-pane>

        <!-- Tab 2: 步骤日志 -->
        <el-tab-pane name="log" class="log-tab-pane">
          <template #label>
            <span>步骤日志</span>
            <el-badge
              v-if="replayRunning"
              is-dot
              style="margin-left: 4px; vertical-align: middle"
            />
          </template>

          <div class="log-section">
            <div class="section-header">
              <span class="section-title">步骤日志</span>
              <span v-if="replayTotalSteps > 0" class="log-progress-text">
                {{ Math.min(replayCompletedSteps, replayTotalSteps) }} / {{ replayTotalSteps }}
                ({{ progressPct }}%)
              </span>
              <el-button
                v-if="stepLogs.length > 0"
                size="small" text
                @click="stepLogs = []"
              >清空</el-button>
            </div>

            <div v-if="stepLogs.length === 0" class="empty-hint">
              回放或录制操作后，实时步骤日志将显示在这里
            </div>

            <div class="timeline" ref="timelineRef">
              <div
                v-for="(entry, i) in stepLogs"
                :key="i"
                class="timeline-entry"
              >
                <div class="timeline-left">
                  <div class="timeline-dot" :class="entry.status === 'error' ? 'error'
                                                    : entry.source === 'record' ? 'record' : 'ok'" />
                  <div v-if="i < stepLogs.length - 1" class="timeline-line" />
                </div>

                <div class="timeline-card">
                  <div class="timeline-card-header">
                    <span class="timeline-seq">#{{ entry.stepIdx + 1 }}</span>
                    <span class="timeline-ts">{{ entry.executedAt }}</span>
                    <el-tag
                      size="small"
                      :type="entry.status === 'error' ? 'danger' : 'success'"
                      style="margin-left: auto"
                    >{{ entry.status === 'error' ? '失败' : '成功' }}</el-tag>
                  </div>

                  <div class="timeline-screenshots">
                    <div class="timeline-shot-wrap">
                      <div class="timeline-shot-label">操作前</div>
                      <img
                        v-if="entry.beforeImg"
                        :src="`data:image/jpeg;base64,${entry.beforeImg}`"
                        class="timeline-shot clickable"
                        title="点击查看高清原图"
                        @click="openImage(entry, 'before')"
                      />
                      <div v-else class="timeline-shot-empty">—</div>
                    </div>
                    <div class="timeline-shot-wrap">
                      <div class="timeline-shot-label">操作后</div>
                      <img
                        v-if="entry.afterImg"
                        :src="`data:image/jpeg;base64,${entry.afterImg}`"
                        class="timeline-shot clickable"
                        title="点击查看高清原图"
                        @click="openImage(entry, 'after')"
                      />
                      <div v-else class="timeline-shot-empty">
                        {{ entry._afterPending ? '…' : '—' }}
                      </div>
                    </div>
                  </div>

                  <div class="timeline-step-info">
                    <span class="timeline-action">{{ entry.actionType }}</span>
                    <span class="timeline-params">{{ entry.params }}</span>
                  </div>
                  <div class="timeline-log-line">
                    执行步骤:[{{ entry.stepIdx + 1 }}]【{{ entry.actionType }}】{{ entry.params }}
                    Action_Parameter&#123;durationMs:{{ entry.durationMs }}&#125;
                  </div>
                </div>
              </div>
            </div>
          </div>
        </el-tab-pane>

      </el-tabs>
    </div>

    <!-- ── Image zoom dialog ──────────────────────────────────────── -->
    <el-dialog
      v-model="dialogVisible"
      title="步骤截图"
      width="min(90vw, 540px)"
      :show-close="true"
      @closed="onDialogClose"
    >
      <div class="dialog-img-wrap">
        <el-icon v-if="dialogLoading" class="dialog-loading"><Loading /></el-icon>
        <img
          v-else-if="dialogImgSrc"
          :src="dialogImgSrc"
          class="dialog-img"
        />
      </div>
    </el-dialog>

  </div>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import { Loading } from '@element-plus/icons-vue'
import MasterScreen from '../components/MasterScreen.vue'
import type { Device, RecordedStep, ReplayScript } from '../types'
import type { GestureEvent } from '../composables/useGesture'
import { fetchDevices, getScreenshot, tapDevice, swipeDevice } from '../api/devices'
import { nearestText } from '../api/ocr'
import { listScripts, createScript, startReplay, getStepImage } from '../api/replay'

// ── Types ──────────────────────────────────────────────────────────────────

interface StepLogEntry {
  stepIdx:     number
  actionType:  string
  params:      string
  status:      'ok' | 'error'
  durationMs:  number
  executedAt:  string
  beforeImg:   string
  afterImg:    string
  source:      'replay' | 'record'
  _afterPending?: boolean
}

// ── Device & stream ────────────────────────────────────────────────────────

const onlineDevices   = ref<Device[]>([])
const selectedUdid    = ref<string>('')
const masterScreenRef = ref<{ captureFrame: () => string | null } | null>(null)
const timelineRef     = ref<HTMLElement | null>(null)

const selectedDevice = computed(() =>
  onlineDevices.value.find(d => d.udid === selectedUdid.value)
)

// ── Recording ──────────────────────────────────────────────────────────────

type RecordedStepUI = RecordedStep & { _identifying?: boolean }

const recordMode     = ref(false)
const recordedSteps  = ref<RecordedStepUI[]>([])
const saveScriptName = ref('')
const savingScript   = ref(false)

let touchDownX      = 0
let touchDownY      = 0
let recordBeforeImg = ''
const SWIPE_THRESHOLD   = 0.02
const WAIT_THRESHOLD_MS = 3000
let lastActionTime = 0

function maybeInsertWait() {
  const now = Date.now()
  if (lastActionTime > 0) {
    const gap = now - lastActionTime
    if (gap > WAIT_THRESHOLD_MS) {
      const waitMs = Math.round(gap / 100) * 100
      recordedSteps.value.push({ type: 'WAIT', hintX: 0, hintY: 0, durationMs: waitMs })
      pushRecordLog({
        stepIdx:    stepLogs.value.length,
        actionType: 'Wait',
        params:     `ms:${waitMs}`,
        status:     'ok',
        durationMs: waitMs,
        executedAt: new Date().toLocaleTimeString(),
        beforeImg:  '',
        afterImg:   '',
        source:     'record',
      })
    }
  }
  lastActionTime = now
}

function onRecordModeChange() {
  lastActionTime = 0
}

function clearSteps() {
  recordedSteps.value = []
}

function handleGesture(event: GestureEvent) {
  if (!selectedUdid.value) return

  if (event.type === 'TOUCH_DOWN') {
    touchDownX = event.x
    touchDownY = event.y
    if (recordMode.value) {
      recordBeforeImg = masterScreenRef.value?.captureFrame() ?? ''
    }
    return
  }

  if (event.type !== 'TOUCH_UP') return

  const dx   = event.x - touchDownX
  const dy   = event.y - touchDownY
  const dist = Math.sqrt(dx * dx + dy * dy)

  if (dist > SWIPE_THRESHOLD) {
    swipeDevice(selectedUdid.value, touchDownX, touchDownY, event.x, event.y)
    if (recordMode.value) {
      maybeInsertWait()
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
      }, 600)
    }
  } else {
    const tapX = event.x
    const tapY = event.y
    tapDevice(selectedUdid.value, tapX, tapY)
    if (recordMode.value) {
      identifyAndRecord(tapX, tapY, recordBeforeImg)
    }
  }
}

async function identifyAndRecord(hintX: number, hintY: number, beforeImg: string) {
  maybeInsertWait()

  const stepIdx = recordedSteps.value.length
  recordedSteps.value.push({
    type: 'SWIPE', hintX, hintY, x2: hintX, y2: hintY, durationMs: 100,
    _identifying: true,
  } as RecordedStepUI)

  const logIdx = stepLogs.value.length
  pushRecordLog({
    stepIdx:    logIdx,
    actionType: 'Click',
    params:     `(${pct(hintX)},${pct(hintY)})`,
    status:     'ok',
    durationMs: 0,
    executedAt: new Date().toLocaleTimeString(),
    beforeImg,
    afterImg:   '',
    source:     'record',
    _afterPending: true,
  })

  setTimeout(() => {
    const after = masterScreenRef.value?.captureFrame() ?? ''
    if (stepLogs.value[logIdx]) {
      stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
    }
  }, 600)

  try {
    const frame = masterScreenRef.value?.captureFrame()
    const img   = frame ?? await getScreenshot(selectedUdid.value)
    const res   = await nearestText(img, hintX, hintY)
    if (res.found) {
      recordedSteps.value[stepIdx] = { type: 'TAP_TEXT', textTarget: res.text, hintX, hintY }
      if (stepLogs.value[logIdx]) {
        stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], params: `text:${res.text}` }
      }
    } else {
      recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _identifying: false }
    }
  } catch {
    if (recordedSteps.value[stepIdx]) {
      recordedSteps.value[stepIdx] = { ...recordedSteps.value[stepIdx], _identifying: false }
    }
  }
}

function pct(v: number) { return `${(v * 100).toFixed(0)}%` }

function describeStep(step: RecordedStep): string {
  if (step.type === 'TAP_TEXT')   return `点击 "${step.textTarget}"`
  if (step.type === 'SWIPE') {
    if (step.x2 === step.hintX && step.y2 === step.hintY)
      return `点击坐标 (${pct(step.hintX)}, ${pct(step.hintY)})`
    return `滑动 (${pct(step.hintX)},${pct(step.hintY)}) → (${pct(step.x2!)},${pct(step.y2!)})`
  }
  if (step.type === 'WAIT')        return `等待 ${((step.durationMs ?? 0) / 1000).toFixed(1)}s`
  if (step.type === 'KEY_EVENT')   return `按键 ${step.keyCode}`
  if (step.type === 'INPUT_EVENT') return `输入 "${step.inputText}"`
  return step.type
}

async function handleSave() {
  if (!saveScriptName.value || !selectedUdid.value || recordedSteps.value.length === 0) return
  savingScript.value = true
  try {
    await createScript({
      name:       saveScriptName.value,
      deviceUdid: selectedUdid.value,
      steps: recordedSteps.value.map(({ _identifying, ...s }) => ({
        type:       s.type,
        textTarget: s.textTarget,
        imageTpl:   s.imageTpl,
        hintX:      s.hintX,
        hintY:      s.hintY,
        x2:         s.x2 ?? s.hintX,
        y2:         s.y2 ?? s.hintY,
        durationMs: s.durationMs ?? 300,
        keyCode:    s.keyCode,
        inputText:  s.inputText,
      })),
    })
    ElMessage.success('脚本已保存')
    recordedSteps.value = []
    saveScriptName.value = ''
    recordMode.value = false
    await loadScripts()
  } catch {
    ElMessage.error('保存失败')
  } finally {
    savingScript.value = false
  }
}

// ── Step log timeline ──────────────────────────────────────────────────────

const stepLogs = ref<StepLogEntry[]>([])

function pushRecordLog(entry: StepLogEntry) {
  stepLogs.value.push(entry)
  nextTick(scrollToBottom)
}

function scrollToBottom() {
  if (timelineRef.value) {
    timelineRef.value.scrollTop = timelineRef.value.scrollHeight
  }
}

// ── Image zoom dialog ────────────────────────────────────────────────────────

const dialogVisible = ref(false)
const dialogLoading = ref(false)
const dialogImgSrc  = ref('')

async function openImage(entry: StepLogEntry, side: 'before' | 'after') {
  const thumbB64 = side === 'before' ? entry.beforeImg : entry.afterImg
  if (!thumbB64) return

  dialogVisible.value = true
  dialogLoading.value = true
  dialogImgSrc.value  = ''

  try {
    if (entry.source === 'record') {
      // Canvas frames are already full-res — show the b64 directly
      dialogImgSrc.value = `data:image/jpeg;base64,${thumbB64}`
    } else {
      // Replay mode: fetch original PNG from backend
      dialogImgSrc.value = await getStepImage(currentRunId.value, entry.stepIdx, side)
    }
  } catch {
    ElMessage.error('图片加载失败')
    dialogVisible.value = false
  } finally {
    dialogLoading.value = false
  }
}

function onDialogClose() {
  if (dialogImgSrc.value.startsWith('blob:')) {
    URL.revokeObjectURL(dialogImgSrc.value)
  }
  dialogImgSrc.value = ''
}

// ── Replay ─────────────────────────────────────────────────────────────────

const scripts              = ref<ReplayScript[]>([])
const loadingScripts       = ref(false)
const replayScriptId       = ref<number | null>(null)
const replayTargetUdid     = ref<string>('')
const replayRunning        = ref(false)
const replayTotalSteps     = ref(0)
const replayCompletedSteps = ref(0)
const currentRunId         = ref('')
const activeTab            = ref('control')

let eventSource: EventSource | null = null

const progressPct = computed(() => {
  if (replayTotalSteps.value === 0) return 0
  return Math.round(
    Math.min(replayCompletedSteps.value, replayTotalSteps.value)
    / replayTotalSteps.value * 100
  )
})

async function loadScripts() {
  loadingScripts.value = true
  try { scripts.value = await listScripts() }
  finally { loadingScripts.value = false }
}

async function handleReplay() {
  if (!replayScriptId.value || !replayTargetUdid.value) return
  stepLogs.value             = []
  replayCompletedSteps.value = 0
  replayTotalSteps.value     = 0
  replayRunning.value        = true

  try {
    const { runId } = await startReplay(replayScriptId.value, replayTargetUdid.value)
    currentRunId.value = runId
    activeTab.value    = 'log'   // auto-switch to log tab
    connectSse(runId)
  } catch {
    ElMessage.error('回放启动失败')
    replayRunning.value = false
  }
}

function connectSse(runId: string) {
  if (eventSource) { eventSource.close(); eventSource = null }

  eventSource = new EventSource(`/api/replay/run/${encodeURIComponent(runId)}/stream`)

  eventSource.addEventListener('step', (e: MessageEvent) => {
    const data = JSON.parse(e.data) as {
      runId: string; stepIdx: number; actionType: string; params: string
      status: string; durationMs: number; executedAt: string
      beforeImg: string; afterImg: string
    }
    stepLogs.value.push({
      stepIdx:    data.stepIdx,
      actionType: data.actionType,
      params:     data.params,
      status:     data.status as 'ok' | 'error',
      durationMs: data.durationMs,
      executedAt: data.executedAt,
      beforeImg:  data.beforeImg,
      afterImg:   data.afterImg,
      source:     'replay',
    })
    replayCompletedSteps.value = data.stepIdx + 1
    if (data.stepIdx + 1 > replayTotalSteps.value) {
      replayTotalSteps.value = data.stepIdx + 1
    }
    nextTick(scrollToBottom)
  })

  eventSource.addEventListener('done', () => {
    replayRunning.value = false
    eventSource?.close()
    eventSource = null
    ElMessage.success('回放完成')
  })

  eventSource.onerror = () => {
    replayRunning.value = false
    eventSource?.close()
    eventSource = null
  }
}

// ── Lifecycle ──────────────────────────────────────────────────────────────

onMounted(async () => {
  const devices = await fetchDevices()
  onlineDevices.value = devices.filter(d => d.status === 'online')
  if (onlineDevices.value.length > 0) selectedUdid.value = onlineDevices.value[0].udid
  await loadScripts()
})

onUnmounted(() => {
  if (eventSource) { eventSource.close(); eventSource = null }
})
</script>

<style scoped>
.record-view {
  display: flex;
  height: calc(100vh - 48px);
  gap: 16px;
  overflow: hidden;
}

/* ── Left panel ── */
.stream-panel {
  display: flex;
  flex-direction: column;
  width: 50%;
  min-width: 320px;
  gap: 8px;
}
.device-select-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.canvas-area {
  flex: 1;
  overflow: hidden;
  background: #000;
  border-radius: 6px;
}

/* ── Right panel ── */
.control-panel {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
  overflow: hidden;
}

/* Tabs fill the control panel; content area scrolls */
.control-tabs {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
}
.control-tabs :deep(.el-tabs__content) {
  flex: 1;
  overflow-y: auto;
  min-height: 0;
}
.control-tabs :deep(.el-tab-pane) {
  height: 100%;
}

.section { flex-shrink: 0; }

/* Log tab pane is a flex column so the timeline can grow to fill space */
.log-tab-pane {
  height: 100%;
}
.log-section {
  height: 100%;
  display: flex;
  flex-direction: column;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  gap: 8px;
  flex-shrink: 0;
}
.section-title {
  font-size: 14px;
  font-weight: 600;
  color: #a78bfa;
}
.log-progress-text {
  font-size: 12px;
  color: #64748b;
  margin-left: auto;
}

/* ── Recorded steps list ── */
.steps-list {
  max-height: 200px;
  overflow-y: auto;
  border: 1px solid #1e293b;
  border-radius: 4px;
  padding: 8px;
  margin-bottom: 10px;
  background: #0c1527;
}
.empty-hint {
  color: #475569;
  font-size: 12px;
  padding: 8px 0;
  text-align: center;
}
.step-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  border-bottom: 1px solid #1e293b;
  font-size: 13px;
}
.step-item:last-child { border-bottom: none; }
.step-identifying { opacity: 0.6; }
.step-desc {
  flex: 1;
  color: #cbd5e1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.step-ocr-hint { font-size: 11px; color: #64748b; flex-shrink: 0; }
.save-bar { display: flex; align-items: center; gap: 8px; }

/* ── Timeline ── */
.timeline {
  flex: 1;
  overflow-y: auto;
  padding-right: 4px;
  min-height: 0;
}
.timeline-entry {
  display: flex;
  gap: 10px;
  align-items: flex-start;
}
.timeline-left {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 14px;
  flex-shrink: 0;
}
.timeline-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex-shrink: 0;
  margin-top: 8px;
}
.timeline-dot.ok     { background: #4ade80; }
.timeline-dot.error  { background: #f87171; }
.timeline-dot.record { background: #60a5fa; }
.timeline-line {
  flex: 1;
  width: 2px;
  background: #1e293b;
  min-height: 16px;
}
.timeline-card {
  flex: 1;
  background: #0c1527;
  border: 1px solid #1e293b;
  border-radius: 6px;
  padding: 8px 10px;
  margin-bottom: 10px;
  font-size: 12px;
  min-width: 0;
}
.timeline-card-header {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
}
.timeline-seq  { color: #a78bfa; font-weight: 600; }
.timeline-ts   { color: #64748b; }

/* ── Screenshots ── */
.timeline-screenshots {
  display: flex;
  gap: 8px;
  margin-bottom: 6px;
}
.timeline-shot-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}
.timeline-shot-label {
  font-size: 10px;
  color: #475569;
}
.timeline-shot {
  width: 52px;
  height: 92px;
  object-fit: cover;
  border-radius: 3px;
  border: 1px solid #1e293b;
}
.timeline-shot.clickable {
  cursor: zoom-in;
  transition: border-color 0.15s;
}
.timeline-shot.clickable:hover {
  border-color: #a78bfa;
}
.timeline-shot-empty {
  width: 52px;
  height: 92px;
  background: #0a1020;
  border-radius: 3px;
  border: 1px solid #1e293b;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #334155;
  font-size: 18px;
}

/* ── Step info ── */
.timeline-step-info { color: #cbd5e1; margin-bottom: 4px; }
.timeline-action {
  font-weight: 600;
  color: #a78bfa;
  margin-right: 4px;
}
.timeline-params { color: #94a3b8; }
.timeline-log-line {
  color: #475569;
  font-family: monospace;
  font-size: 11px;
  word-break: break-all;
}

/* ── Image zoom dialog ── */
.dialog-img-wrap {
  display: flex;
  justify-content: center;
  align-items: center;
  min-height: 200px;
}
.dialog-img {
  max-width: 100%;
  max-height: 80vh;
  border-radius: 4px;
}
.dialog-loading {
  font-size: 32px;
  color: #a78bfa;
  animation: spin 1s linear infinite;
}
@keyframes spin {
  from { transform: rotate(0deg); }
  to   { transform: rotate(360deg); }
}
</style>
```

- [ ] **Step 2: TypeScript check**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit 2>&1
```

Expected: no output (zero errors).

- [ ] **Step 3: Manual verification**

1. Open http://localhost:5173/record
2. Two tabs visible: "录制 & 回放" | "步骤日志"
3. Select a script + device → click "开始回放" → page auto-switches to "步骤日志" tab; a pulsing blue dot appears on the tab label while running
4. Replay finishes → timeline cards appear with before/after thumbnails
5. Hover over a thumbnail → border turns purple; cursor becomes zoom-in
6. Click a thumbnail → dialog opens with full-res PNG (adb screencap, original resolution)
7. Close dialog → blob URL is revoked (no memory leak)
8. Switch to "录制 & 回放" tab → recording mode still works, record-mode thumbnail click shows canvas frame in dialog

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/RecordView.vue
git commit -m "feat: tab layout + HD image zoom dialog in RecordView"
```

---

## Self-Review

### Spec coverage

- [x] SSE thumbnails unchanged → `ImageUtils.resizeToThumbnail` still used, thumbnail still in SSE payload
- [x] Original stored in-memory → `ImageTempStore.store(runId, i, "before/after", raw)`
- [x] 15-min TTL + scheduled cleanup → `TTL_MS = 15 * 60 * 1000L`, `@Scheduled(fixedDelay=60_000)`
- [x] Key = `runId:stepIdx:side` (no separate UUID) → `key()` helper in `ImageTempStore`
- [x] `GET /run/{runId}/step/{stepIdx}/image?side=before|after` → Task 3
- [x] Returns PNG bytes → `produces = MediaType.IMAGE_PNG_VALUE`, `ResponseEntity<byte[]>`
- [x] 404 on expired/missing → `Optional.empty()` path in `getStepImage`
- [x] Two tabs [录制 & 回放] + [步骤日志] → Task 5 `el-tabs`
- [x] Auto-switch to log tab on replay start → `activeTab.value = 'log'` in `handleReplay`
- [x] Click thumbnail → dialog → recording uses base64 directly, replay fetches backend → `openImage()`
- [x] Blob URL revoked on close → `onDialogClose` + `URL.revokeObjectURL`
- [x] `@EnableScheduling` already present in `SyncApiApplication` → no change needed

### Placeholder scan

No TBDs, TODOs, or incomplete sections found.

### Type consistency

- `getStepImage(runId, stepIdx, side)` — defined Task 4, imported + called in Task 5 `openImage` ✓
- `ImageTempStore.store(runId, stepIdx, side, base64Png)` — defined Task 1, called Task 2 ✓
- `ImageTempStore.get(runId, stepIdx, side)` — defined Task 1, called Task 3 ✓
- `StepLogEntry.source: 'replay' | 'record'` — checked in `openImage`, matches how entries are created in both `connectSse` (replay) and `pushRecordLog` (record) ✓
- `currentRunId.value` — set in `handleReplay`, read in `openImage` — both in same component scope ✓
