# Replay Step Log — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a real-time vertical timeline log panel to RecordView that shows before/after thumbnails and step metadata for every replay or recording action, pushed via SSE.

**Architecture:** Backend captures screenshots around each replay step, resizes them to 360px JPEG thumbnails, and pushes the full payload (including images) via a per-run `SseEmitter`. Text-only step metadata is persisted to `replay_step_logs`. The frontend opens an `EventSource` on replay start and appends a card to the timeline on every SSE `step` event. Recording mode bypasses the backend: the frontend captures canvas frames directly and appends timeline cards in the same format.

**Tech Stack:** Spring Boot `SseEmitter`, Java `ImageIO` JPEG compression, Vue 3 `EventSource` API, CSS vertical timeline.

---

## File Map

| File | Action | Purpose |
|------|--------|---------|
| `sync-api/src/main/resources/schema.sql` | Modify | Add `replay_step_logs` table |
| `sync-core/src/main/java/com/sync/core/entity/ReplayStepLog.java` | Create | JPA entity for text-only log row |
| `sync-core/src/main/java/com/sync/core/repository/ReplayStepLogRepository.java` | Create | Spring Data repo with `findByRunIdOrderByStepIdx` |
| `sync-api/src/main/java/com/sync/api/util/ImageUtils.java` | Create | Static `resizeToThumbnail(base64)` helper |
| `sync-api/src/main/java/com/sync/api/service/ReplayStepLogService.java` | Create | SSE emitter registry + `pushAndSave` |
| `sync-api/src/main/java/com/sync/api/service/ReplayService.java` | Modify | Capture before/after screenshots; call `pushAndSave`; change `executeStep` to accept pre-captured image |
| `sync-api/src/main/java/com/sync/api/controller/ReplayController.java` | Modify | Add `GET /run/{runId}/stream` and `GET /run/{runId}/logs` |
| `sync-frontend/src/views/RecordView.vue` | Modify | SSE client; timeline panel; recording-mode screenshot capture |

---

## Task 1: DB table + JPA entity + repository

**Files:**
- Modify: `sync-api/src/main/resources/schema.sql`
- Create: `sync-core/src/main/java/com/sync/core/entity/ReplayStepLog.java`
- Create: `sync-core/src/main/java/com/sync/core/repository/ReplayStepLogRepository.java`

- [ ] **Step 1: Add the table to schema.sql**

Append to the end of `sync-api/src/main/resources/schema.sql`:

```sql
CREATE TABLE IF NOT EXISTS replay_step_logs (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id       VARCHAR(36)  NOT NULL COMMENT 'UUID from replayAsync',
    step_idx     INT          NOT NULL COMMENT '0-based step index',
    action_type  VARCHAR(16)  NOT NULL COMMENT 'Click | Swipe | Wait | Key | Text',
    params       VARCHAR(512) COMMENT 'human-readable params, e.g. text:确认下单',
    status       VARCHAR(16)  NOT NULL DEFAULT 'ok' COMMENT 'ok | error',
    duration_ms  INT          NOT NULL DEFAULT 0,
    executed_at  DATETIME(3)  NOT NULL,
    INDEX idx_replay_step_logs_run (run_id)
);
```

- [ ] **Step 2: Apply the table to the running MySQL container**

```bash
docker exec sync-mysql mysql -uroot -psync123 sync_platform -e "
CREATE TABLE IF NOT EXISTS replay_step_logs (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id       VARCHAR(36)  NOT NULL,
    step_idx     INT          NOT NULL,
    action_type  VARCHAR(16)  NOT NULL,
    params       VARCHAR(512),
    status       VARCHAR(16)  NOT NULL DEFAULT 'ok',
    duration_ms  INT          NOT NULL DEFAULT 0,
    executed_at  DATETIME(3)  NOT NULL,
    INDEX idx_replay_step_logs_run (run_id)
);"
```

Expected: no output (success).

- [ ] **Step 3: Create `ReplayStepLog.java`**

```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "replay_step_logs")
public class ReplayStepLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false, length = 36)
    private String runId;

    @Column(name = "step_idx", nullable = false)
    private int stepIdx;

    /** Click | Swipe | Wait | Key | Text */
    @Column(name = "action_type", nullable = false, length = 16)
    private String actionType;

    @Column(length = 512)
    private String params;

    @Column(nullable = false, length = 16)
    private String status = "ok";

    @Column(name = "duration_ms", nullable = false)
    private int durationMs;

    @Column(name = "executed_at", nullable = false)
    private LocalDateTime executedAt;
}
```

- [ ] **Step 4: Create `ReplayStepLogRepository.java`**

```java
package com.sync.core.repository;

import com.sync.core.entity.ReplayStepLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReplayStepLogRepository extends JpaRepository<ReplayStepLog, Long> {
    List<ReplayStepLog> findByRunIdOrderByStepIdx(String runId);
}
```

- [ ] **Step 5: Build sync-core to confirm no compile errors**

```bash
cd /Users/mt/sync-platform && mvn install -pl sync-core -am -q 2>&1 | tail -5
```

Expected: `BUILD SUCCESS` (JVM warnings about byte-buddy are normal).

- [ ] **Step 6: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/resources/schema.sql \
        sync-core/src/main/java/com/sync/core/entity/ReplayStepLog.java \
        sync-core/src/main/java/com/sync/core/repository/ReplayStepLogRepository.java
git commit -m "feat: add replay_step_logs table, entity, and repository"
```

---

## Task 2: ImageUtils — JPEG thumbnail resizer

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/util/ImageUtils.java`

- [ ] **Step 1: Create `ImageUtils.java`**

```java
package com.sync.api.util;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Base64;

public class ImageUtils {

    private static final int THUMB_MAX_WIDTH = 360;
    private static final float JPEG_QUALITY  = 0.70f;

    /**
     * Decodes a base64-encoded PNG/JPEG image, resizes it so the width is at
     * most 360 px (preserving aspect ratio), re-encodes as JPEG at quality 0.70,
     * and returns the new base64 string.
     *
     * Returns the original string unchanged on any decoding or encoding error.
     */
    public static String resizeToThumbnail(String base64Input) {
        if (base64Input == null || base64Input.isEmpty()) return base64Input;
        try {
            byte[] inputBytes = Base64.getDecoder().decode(base64Input);
            BufferedImage original = ImageIO.read(new ByteArrayInputStream(inputBytes));
            if (original == null) return base64Input;

            int origW = original.getWidth();
            int origH = original.getHeight();
            int newW  = origW <= THUMB_MAX_WIDTH ? origW : THUMB_MAX_WIDTH;
            int newH  = (int) Math.round((double) origH * newW / origW);

            BufferedImage resized = new BufferedImage(newW, newH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = resized.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                               RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(original, 0, 0, newW, newH, null);
            g.dispose();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(JPEG_QUALITY);
            writer.setOutput(ImageIO.createImageOutputStream(out));
            writer.write(null, new IIOImage(resized, null, null), param);
            writer.dispose();

            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception e) {
            return base64Input;
        }
    }
}
```

- [ ] **Step 2: Build sync-api to confirm no compile errors**

```bash
cd /Users/mt/sync-platform && mvn compile -pl sync-api -am -q 2>&1 | tail -5
```

Expected: `BUILD SUCCESS`.

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/util/ImageUtils.java
git commit -m "feat: add ImageUtils.resizeToThumbnail (360px JPEG 70%)"
```

---

## Task 3: ReplayStepLogService — SSE registry + persist + push

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/ReplayStepLogService.java`

- [ ] **Step 1: Create `ReplayStepLogService.java`**

```java
package com.sync.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.core.entity.ReplayStepLog;
import com.sync.core.repository.ReplayStepLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReplayStepLogService {

    private final ReplayStepLogRepository logRepo;
    private final ObjectMapper            objectMapper;

    /** One SseEmitter per active runId. */
    private final Map<String, SseEmitter> emitters = new ConcurrentHashMap<>();

    // ── SSE lifecycle ────────────────────────────────────────────────────────

    /**
     * Creates and registers an SseEmitter for the given runId.
     * Call this from the controller's GET /run/{runId}/stream endpoint.
     */
    public SseEmitter createEmitter(String runId) {
        SseEmitter emitter = new SseEmitter(5 * 60 * 1000L); // 5-minute timeout
        emitters.put(runId, emitter);
        Runnable cleanup = () -> emitters.remove(runId);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
        return emitter;
    }

    /**
     * Signals replay completion to the SSE client, then closes and removes the emitter.
     * Call this after the replay loop finishes (success or error).
     */
    public void pushDone(String runId) {
        SseEmitter emitter = emitters.get(runId);
        if (emitter == null) return;
        try {
            emitter.send(SseEmitter.event().name("done").data("{}"));
            emitter.complete();
        } catch (Exception e) {
            log.warn("[SSE] pushDone failed for runId={}: {}", runId, e.getMessage());
        } finally {
            emitters.remove(runId);
        }
    }

    // ── Step logging ─────────────────────────────────────────────────────────

    /**
     * Persists text-only metadata to DB, then pushes the full payload
     * (including thumbnail base64 images) via SSE to the connected browser.
     *
     * @param beforeImg base64 JPEG thumbnail captured before the step, or "" if unavailable
     * @param afterImg  base64 JPEG thumbnail captured after the step, or "" if unavailable
     */
    public void pushAndSave(String runId, int stepIdx, String actionType,
                            String params, String status, int durationMs,
                            LocalDateTime executedAt,
                            String beforeImg, String afterImg) {
        // 1. Persist text metadata (no images)
        ReplayStepLog entry = new ReplayStepLog();
        entry.setRunId(runId);
        entry.setStepIdx(stepIdx);
        entry.setActionType(actionType);
        entry.setParams(params);
        entry.setStatus(status);
        entry.setDurationMs(durationMs);
        entry.setExecutedAt(executedAt);
        logRepo.save(entry);

        // 2. Push full payload via SSE (images included)
        SseEmitter emitter = emitters.get(runId);
        if (emitter == null) return;
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("runId",       runId);
            payload.put("stepIdx",     stepIdx);
            payload.put("actionType",  actionType);
            payload.put("params",      params != null ? params : "");
            payload.put("status",      status);
            payload.put("durationMs",  durationMs);
            payload.put("executedAt",  executedAt.toString());
            payload.put("beforeImg",   beforeImg != null ? beforeImg : "");
            payload.put("afterImg",    afterImg  != null ? afterImg  : "");

            emitter.send(SseEmitter.event()
                    .name("step")
                    .data(objectMapper.writeValueAsString(payload)));
        } catch (Exception e) {
            log.warn("[SSE] pushAndSave failed for runId={} step={}: {}", runId, stepIdx, e.getMessage());
            emitters.remove(runId);
        }
    }

    // ── History query ────────────────────────────────────────────────────────

    public List<ReplayStepLog> getLogs(String runId) {
        return logRepo.findByRunIdOrderByStepIdx(runId);
    }
}
```

- [ ] **Step 2: Build sync-api**

```bash
cd /Users/mt/sync-platform && mvn compile -pl sync-api -am -q 2>&1 | tail -5
```

Expected: `BUILD SUCCESS`.

- [ ] **Step 3: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/ReplayStepLogService.java
git commit -m "feat: add ReplayStepLogService with SSE push + DB persist"
```

---

## Task 4: Modify ReplayService — screenshot capture + step logging

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`

Key design: `executeStep` is changed to accept a `String preCapture` parameter (the full-res screenshot taken just before the step). TAP_TEXT and TAP_IMAGE reuse this image for OCR/SIFT instead of calling `screenshot.getBase64Png()` again, avoiding a duplicate adb screencap call.

- [ ] **Step 1: Add imports and inject `ReplayStepLogService`**

In `ReplayService.java`, add these imports and field:

Add to imports:
```java
import com.sync.api.util.ImageUtils;
import java.time.LocalDateTime;
```

Add to fields (after `deviceService`):
```java
private final ReplayStepLogService stepLogService;
```

- [ ] **Step 2: Add `mapActionType` and `buildParams` private helpers**

Add these two methods anywhere in the class (e.g., after `runAdb`):

```java
private static String mapActionType(String type) {
    return switch (type) {
        case "TAP_TEXT", "TAP_IMAGE" -> "Click";
        case "SWIPE"                 -> "Swipe";
        case "WAIT"                  -> "Wait";
        case "KEY_EVENT"             -> "Key";
        case "INPUT_EVENT"           -> "Text";
        default                      -> type;
    };
}

private static String buildParams(ReplayStep step) {
    return switch (step.getType()) {
        case "TAP_TEXT"   -> "text:" + step.getTextTarget();
        case "TAP_IMAGE"  -> "image_template";
        case "SWIPE"      -> String.format("(%.0f%%,%.0f%%)→(%.0f%%,%.0f%%)",
                step.getHintX() * 100, step.getHintY() * 100,
                step.getX2()    * 100, step.getY2()    * 100);
        case "WAIT"       -> "ms:" + step.getDurationMs();
        case "KEY_EVENT"  -> "keycode:" + step.getKeyCode();
        case "INPUT_EVENT"-> "text:" + step.getInputText();
        default           -> "";
    };
}
```

- [ ] **Step 3: Replace the replay loop in `replayAsync`**

Replace the entire `for` loop (lines 109–127) with:

```java
for (int i = 0; i < steps.size(); i++) {
    ReplayStep step  = steps.get(i);
    String desc      = step.getType()
            + (step.getTextTarget() != null ? " \"" + step.getTextTarget() + "\"" : "");
    runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
            "running", total, i, desc));

    boolean isWait      = "WAIT".equals(step.getType());
    String  beforeImg   = "";
    String  afterImg    = "";
    String  stepStatus  = "ok";
    LocalDateTime executedAt = LocalDateTime.now();
    long t0 = System.currentTimeMillis();

    // Capture before screenshot (skip for WAIT — nothing to see)
    String rawBefore = "";
    if (!isWait) {
        try {
            rawBefore = screenshot.getBase64Png(targetUdid);
            beforeImg = ImageUtils.resizeToThumbnail(rawBefore);
        } catch (Exception e) {
            log.warn("[Replay] before-screenshot failed at step {}: {}", i, e.getMessage());
        }
    }

    try {
        // Pass rawBefore so TAP_TEXT/TAP_IMAGE can reuse it for OCR instead of re-capturing
        executeStep(step, targetUdid, screenW, screenH, rawBefore);
    } catch (InterruptedException ie) {
        Thread.currentThread().interrupt();
        log.warn("[Replay] Interrupted at step {}", step.getStepOrder());
        runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                "error", total, i, "interrupted"));
        stepLogService.pushDone(runId);
        return;
    } catch (Exception e) {
        stepStatus = "error";
        log.error("[Replay] Step {} failed: {}", step.getStepOrder(), e.getMessage());
    }

    // Capture after screenshot and finish settle (skip for WAIT)
    if (!isWait) {
        try {
            Thread.sleep(600);
            afterImg = ImageUtils.resizeToThumbnail(screenshot.getBase64Png(targetUdid));
            Thread.sleep(200); // total settle = 800ms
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

    int durationMs = (int) (System.currentTimeMillis() - t0);
    stepLogService.pushAndSave(runId, i, mapActionType(step.getType()),
            buildParams(step), stepStatus, durationMs, executedAt, beforeImg, afterImg);
}
```

Also add a `pushDone` call after the loop (replace the existing `log.info("[Replay] Finished...")` line):

```java
runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
        "done", total, total, "done"));
stepLogService.pushDone(runId);
log.info("[Replay] Finished runId={} script={} device={}", runId, scriptId, targetUdid);
```

- [ ] **Step 4: Update `executeStep` signature to accept `preCapture`**

Change the signature of `executeStep` from:
```java
private void executeStep(ReplayStep step, String udid, int screenW, int screenH) throws Exception {
```
to:
```java
private void executeStep(ReplayStep step, String udid, int screenW, int screenH,
                         String preCapture) throws Exception {
```

And in the `TAP_TEXT` and `TAP_IMAGE` cases, replace `screenshot.getBase64Png(udid)` with:
```java
String img = (preCapture != null && !preCapture.isEmpty())
        ? preCapture : screenshot.getBase64Png(udid);
```

Full updated cases:
```java
case "TAP_TEXT" -> {
    String img = (preCapture != null && !preCapture.isEmpty())
            ? preCapture : screenshot.getBase64Png(udid);
    OcrProxyService.OcrClickResult res =
        ocr.clickByText(img, step.getTextTarget(), step.getHintX(), step.getHintY());
    double tapX = res.isFound() ? res.getX() : step.getHintX();
    double tapY = res.isFound() ? res.getY() : step.getHintY();
    if (!res.isFound()) log.warn("[Replay] Text '{}' not found, using hint coords", step.getTextTarget());
    adb.tap(udid, tapX, tapY, screenW, screenH);
}
case "TAP_IMAGE" -> {
    String img = (preCapture != null && !preCapture.isEmpty())
            ? preCapture : screenshot.getBase64Png(udid);
    OcrProxyService.FindTemplateResult res =
        ocr.findTemplate(img, step.getImageTpl());
    double tapX = res.isFound() ? res.getX() : step.getHintX();
    double tapY = res.isFound() ? res.getY() : step.getHintY();
    if (!res.isFound()) log.warn("[Replay] Template not found, using hint coords");
    adb.tap(udid, tapX, tapY, screenW, screenH);
}
```

- [ ] **Step 5: Build sync-api**

```bash
cd /Users/mt/sync-platform && mvn compile -pl sync-api -am -q 2>&1 | tail -5
```

Expected: `BUILD SUCCESS`.

- [ ] **Step 6: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/service/ReplayService.java
git commit -m "feat: capture before/after screenshots in replay loop, push to SSE"
```

---

## Task 5: Add SSE + logs endpoints to ReplayController

**Files:**
- Modify: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`

- [ ] **Step 1: Add imports and inject `ReplayStepLogService`**

Add imports:
```java
import com.sync.api.service.ReplayStepLogService;
import com.sync.core.entity.ReplayStepLog;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
```

Add field after `replayService`:
```java
private final ReplayStepLogService stepLogService;
```

- [ ] **Step 2: Add SSE stream endpoint**

Add after the `getRunStatus` method:

```java
/**
 * SSE stream for real-time step log events.
 * The frontend opens this with {@code new EventSource('/api/replay/run/{runId}/stream')}.
 * Events: "step" (one per executed step), "done" (replay finished).
 */
@GetMapping(value = "/run/{runId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public SseEmitter streamRunEvents(@PathVariable String runId) {
    return stepLogService.createEmitter(runId);
}

/**
 * Returns all persisted text-only step logs for a completed run.
 * Used for report generation — images are NOT included (not persisted).
 */
@GetMapping("/run/{runId}/logs")
public List<ReplayStepLog> getRunLogs(@PathVariable String runId) {
    return stepLogService.getLogs(runId);
}
```

- [ ] **Step 3: Build the full backend**

```bash
cd /Users/mt/sync-platform && mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q 2>&1 | tail -5
```

Expected: `BUILD SUCCESS`.

- [ ] **Step 4: Restart sync-api**

```bash
pkill -f "spring-boot:run" 2>/dev/null
sleep 2
nohup mvn -f /Users/mt/sync-platform/sync-api/pom.xml spring-boot:run > /tmp/sync-api.log 2>&1 &
sleep 14 && grep -E "Started|ERROR" /tmp/sync-api.log | tail -3
```

Expected: `Started SyncApiApplication in N seconds`.

- [ ] **Step 5: Smoke-test both new endpoints**

```bash
# SSE endpoint should return 200 with text/event-stream content-type
curl -s -o /dev/null -w "%{http_code} %{content_type}" \
  "http://localhost:8080/api/replay/run/fake-id/stream" &
sleep 2 && kill %1

# Logs endpoint for a known runId (returns [] because fake-id has no logs)
curl -s "http://localhost:8080/api/replay/run/fake-id/logs"
```

Expected: first curl shows `200 text/event-stream`; second shows `[]`.

- [ ] **Step 6: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-api/src/main/java/com/sync/api/controller/ReplayController.java
git commit -m "feat: add GET /run/{runId}/stream (SSE) and /logs endpoints"
```

---

## Task 6: RecordView.vue — timeline panel + SSE client + recording screenshots

**Files:**
- Modify: `sync-frontend/src/views/RecordView.vue`

This task replaces the current polling-based progress block with a vertical timeline log panel and adds before/after screenshot capture in recording mode.

### What changes

| Area | Before | After |
|------|--------|-------|
| Replay progress | `replayStatus` ref + 500ms `setInterval` poll | `stepLogs` array + `EventSource` SSE |
| Right panel bottom | Single `replay-progress` div | Timeline `<div class="step-log-panel">` |
| Recording handler | Gesture → record step | Gesture → record step + push `StepLogEntry` to timeline |
| TOUCH_DOWN | Store x/y | Store x/y + capture `beforeImg` (canvas frame) |

- [ ] **Step 1: Replace the entire file with the new version**

Full new content for `sync-frontend/src/views/RecordView.vue`:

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

    <!-- ── Right: Control Panel ──────────────────────────────────── -->
    <div class="control-panel">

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

      <el-divider style="margin: 12px 0" />

      <!-- Step log timeline -->
      <div class="section log-section">
        <div class="section-header">
          <span class="section-title">步骤日志</span>
          <!-- Inline progress: only shown during/after replay -->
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
            <!-- Left: dot + vertical line -->
            <div class="timeline-left">
              <div class="timeline-dot" :class="entry.status === 'error' ? 'error'
                                                : entry.source === 'record' ? 'record' : 'ok'" />
              <div v-if="i < stepLogs.length - 1" class="timeline-line" />
            </div>

            <!-- Right: card -->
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

              <!-- Before / After screenshots -->
              <div class="timeline-screenshots">
                <div class="timeline-shot-wrap">
                  <div class="timeline-shot-label">操作前</div>
                  <img
                    v-if="entry.beforeImg"
                    :src="`data:image/jpeg;base64,${entry.beforeImg}`"
                    class="timeline-shot"
                  />
                  <div v-else class="timeline-shot-empty">—</div>
                </div>
                <div class="timeline-shot-wrap">
                  <div class="timeline-shot-label">操作后</div>
                  <img
                    v-if="entry.afterImg"
                    :src="`data:image/jpeg;base64,${entry.afterImg}`"
                    class="timeline-shot"
                  />
                  <div v-else class="timeline-shot-empty">
                    {{ entry._afterPending ? '…' : '—' }}
                  </div>
                </div>
              </div>

              <!-- Step info -->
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

    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, nextTick, onMounted, onUnmounted } from 'vue'
import { ElMessage } from 'element-plus'
import MasterScreen from '../components/MasterScreen.vue'
import type { Device, RecordedStep, ReplayScript } from '../types'
import type { GestureEvent } from '../composables/useGesture'
import { fetchDevices, getScreenshot, tapDevice, swipeDevice } from '../api/devices'
import { nearestText } from '../api/ocr'
import { listScripts, createScript, startReplay } from '../api/replay'

// ── Types ──────────────────────────────────────────────────────────────────

interface StepLogEntry {
  stepIdx:     number
  actionType:  string          // Click | Swipe | Wait | Key | Text
  params:      string
  status:      'ok' | 'error'
  durationMs:  number
  executedAt:  string          // ISO string or locale string
  beforeImg:   string          // base64 JPEG, may be ''
  afterImg:    string          // base64 JPEG, may be ''
  source:      'replay' | 'record'
  _afterPending?: boolean      // true while waiting for after-screenshot in record mode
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

let touchDownX    = 0
let touchDownY    = 0
let recordBeforeImg = ''           // canvas frame captured at TOUCH_DOWN
const SWIPE_THRESHOLD  = 0.02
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
    // Capture canvas frame synchronously — this is the "before" state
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

  // Add recordedStep placeholder
  const stepIdx = recordedSteps.value.length
  recordedSteps.value.push({
    type: 'SWIPE', hintX, hintY, x2: hintX, y2: hintY, durationMs: 100,
    _identifying: true,
  } as RecordedStepUI)

  // Add timeline log placeholder immediately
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

  // Capture after screenshot in background
  setTimeout(() => {
    const after = masterScreenRef.value?.captureFrame() ?? ''
    if (stepLogs.value[logIdx]) {
      stepLogs.value[logIdx] = { ...stepLogs.value[logIdx], afterImg: after, _afterPending: false }
    }
  }, 600)

  // OCR identification — updates both recordedStep and log entry params
  try {
    const frame = masterScreenRef.value?.captureFrame()
    const img   = frame ?? await getScreenshot(selectedUdid.value)
    const res   = await nearestText(img, hintX, hintY)
    if (res.found) {
      recordedSteps.value[stepIdx] = {
        type: 'TAP_TEXT', textTarget: res.text, hintX, hintY,
      }
      if (stepLogs.value[logIdx]) {
        stepLogs.value[logIdx] = {
          ...stepLogs.value[logIdx],
          params: `text:${res.text}`,
        }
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
  if (step.type === 'TAP_TEXT')  return `点击 "${step.textTarget}"`
  if (step.type === 'SWIPE') {
    if (step.x2 === step.hintX && step.y2 === step.hintY)
      return `点击坐标 (${pct(step.hintX)}, ${pct(step.hintY)})`
    return `滑动 (${pct(step.hintX)},${pct(step.hintY)}) → (${pct(step.x2!)},${pct(step.y2!)})`
  }
  if (step.type === 'WAIT')       return `等待 ${((step.durationMs ?? 0) / 1000).toFixed(1)}s`
  if (step.type === 'KEY_EVENT')  return `按键 ${step.keyCode}`
  if (step.type === 'INPUT_EVENT')return `输入 "${step.inputText}"`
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

// ── Replay ─────────────────────────────────────────────────────────────────

const scripts           = ref<ReplayScript[]>([])
const loadingScripts    = ref(false)
const replayScriptId    = ref<number | null>(null)
const replayTargetUdid  = ref<string>('')
const replayRunning     = ref(false)
const replayTotalSteps  = ref(0)
const replayCompletedSteps = ref(0)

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
  stepLogs.value = []
  replayCompletedSteps.value = 0
  replayRunning.value = true

  // Look up total steps from the selected script's step count
  // (we don't have it client-side, so we'll count as SSE events arrive)
  replayTotalSteps.value = 0

  try {
    const { runId } = await startReplay(replayScriptId.value, replayTargetUdid.value)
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
      status:     (data.status as 'ok' | 'error'),
      durationMs: data.durationMs,
      executedAt: data.executedAt,
      beforeImg:  data.beforeImg,
      afterImg:   data.afterImg,
      source:     'replay',
    })
    replayCompletedSteps.value = data.stepIdx + 1
    // Update total steps estimate (stepIdx is 0-based, so total >= stepIdx+1)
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
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.section { flex-shrink: 0; }
.log-section {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}
.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  gap: 8px;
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

/* ── Recorded steps list (top-right) ── */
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
  cursor: pointer;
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
</style>
```

- [ ] **Step 2: TypeScript check**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx vue-tsc --noEmit 2>&1
```

Expected: no output (zero errors).

- [ ] **Step 3: Manual verification**

1. Open http://localhost:5173/record
2. Select a device → stream should appear
3. **Test replay:** select a script and device → click "开始回放" → timeline cards should appear in real-time, each showing before/after thumbnails, action type, params
4. **Test recording:** enable "录制中" switch → tap on device → timeline card appears (before screenshot immediately, after screenshot fills in ~600ms later, params update after OCR)
5. **Test WAIT auto-insert:** enable record, tap, wait 4s, tap again → a green "Wait" log entry should appear between the two tap entries

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/RecordView.vue
git commit -m "feat: replace polling with SSE timeline; add before/after screenshots in log cards"
```

---

## Self-Review

### Spec coverage check
- [x] Vertical timeline with dots and connecting lines → `.timeline-entry` / `.timeline-left` / `.timeline-dot` / `.timeline-line`
- [x] `#N timestamp` header per card → `.timeline-card-header` with `entry.stepIdx + 1` and `entry.executedAt`
- [x] Before / after screenshots side by side → `.timeline-screenshots` with two `.timeline-shot-wrap` divs
- [x] Step name + params → `.timeline-step-info`
- [x] Execution log line → `.timeline-log-line`
- [x] Real-time append (SSE `step` event → `stepLogs.value.push`) → Task 6, `connectSse`
- [x] Progress bar preserved → `log-progress-text` counter in log section header
- [x] Recording mode reuses log panel → `pushRecordLog` calls in `handleGesture` / `identifyAndRecord`
- [x] Before screenshot = canvas frame at TOUCH_DOWN → `recordBeforeImg = captureFrame()`
- [x] After screenshot = canvas frame 600ms after action → `setTimeout(600)` in all branches
- [x] Backend step metadata persisted (no images) → `ReplayStepLog` entity + `logRepo.save()` in `pushAndSave`
- [x] `GET /run/{runId}/logs` for report use → Task 5
- [x] SSE drop on refresh is acceptable — metadata still in DB → no recovery logic needed
- [x] WAIT steps skip before/after screenshots → `isWait` guard in Task 4 loop
- [x] TAP_TEXT reuses pre-captured screenshot for OCR → `preCapture` param in `executeStep`

### Placeholder scan
No TBDs, TODOs, or "similar to Task N" references found.

### Type consistency
- `StepLogEntry` defined in Task 6 frontend — all fields match SSE payload from Task 3 backend
- `pushAndSave(runId, stepIdx, actionType, params, status, durationMs, executedAt, beforeImg, afterImg)` — signature consistent between Task 3 definition and Task 4 call sites
- `executeStep(step, udid, screenW, screenH, preCapture)` — Task 4 definition matches Task 4 call site
- `createEmitter` / `pushDone` / `pushAndSave` / `getLogs` — Task 3 definitions match Task 5 call sites
