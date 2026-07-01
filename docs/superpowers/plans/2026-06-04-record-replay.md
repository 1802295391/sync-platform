# Record-and-Replay Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add recording and replay of user gestures — record a sequence of OCR-identified taps and swipes, persist them as reusable scripts, then replay them on any slave device using OCR text matching for cross-resolution accuracy.

**Architecture:** Recording mode hooks into the existing `handleOcrTap` flow in `ConsoleView.vue` to capture resolved step data (text target + normalized coordinates). Replay is a server-side sequential executor in `ReplayService.java` that calls `OcrProxyService.clickByText` + `AdbCommandExecutor.tap/execute` for each step. SIFT image template matching is added to the Python OCR service as a fallback for icon targets. Scripts are persisted in two new MySQL tables (`replay_scripts`, `replay_steps`).

**Tech Stack:** Java 21 + Spring Boot (sync-api/sync-core), Vue 3 + TypeScript (sync-frontend), Python FastAPI + OpenCV (sync-ocr), MySQL 8

---

## File Structure

**New files:**
- `sync-core/src/main/java/com/sync/core/entity/ReplayScript.java` — JPA entity for a named script
- `sync-core/src/main/java/com/sync/core/entity/ReplayStep.java` — JPA entity for one step within a script
- `sync-core/src/main/java/com/sync/core/repository/ReplayScriptRepository.java` — Spring Data repo
- `sync-core/src/main/java/com/sync/core/repository/ReplayStepRepository.java` — Spring Data repo
- `sync-api/src/main/java/com/sync/api/controller/ReplayController.java` — REST CRUD + replay trigger
- `sync-api/src/main/java/com/sync/api/service/ReplayService.java` — sequential replay executor
- `sync-frontend/src/api/replay.ts` — frontend API client for scripts

**Modified files:**
- `sync-api/src/main/resources/schema.sql` — add two new tables
- `sync-core/src/main/java/com/sync/core/service/OcrProxyService.java` — add `findTemplate()` method
- `sync-ocr/app/models.py` — add `FindTemplateRequest` / `FindTemplateResponse`
- `sync-ocr/app/ocr_service.py` — add `find_template()` method using SIFT
- `sync-ocr/app/main.py` — add `/ocr/find_template` endpoint
- `sync-frontend/src/types/index.ts` — add `ReplayScript`, `ReplayStep`, `RecordedStep` types
- `sync-frontend/src/views/ConsoleView.vue` — add record mode toggle + step capture

---

## Task 1: Database schema — replay_scripts and replay_steps

**Files:**
- Modify: `sync-api/src/main/resources/schema.sql`

- [ ] **Step 1: Add two tables to schema.sql**

Append after the existing `session_slaves` table:

```sql
CREATE TABLE IF NOT EXISTS replay_scripts (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    device_udid VARCHAR(64)  NOT NULL COMMENT '录制时使用的设备（提示信息，回放不强制匹配）',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_replay_scripts_udid (device_udid)
);

CREATE TABLE IF NOT EXISTS replay_steps (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    script_id    BIGINT       NOT NULL,
    step_order   INT          NOT NULL COMMENT '步骤顺序，从 0 开始',
    type         VARCHAR(16)  NOT NULL COMMENT 'TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | INPUT_EVENT',
    text_target  VARCHAR(256) COMMENT 'TAP_TEXT: OCR 目标文字',
    image_tpl    MEDIUMTEXT   COMMENT 'TAP_IMAGE: 模板截图 base64（SIFT 匹配用）',
    hint_x       DOUBLE       NOT NULL DEFAULT 0 COMMENT '点击 hint 归一化 x（0~1）',
    hint_y       DOUBLE       NOT NULL DEFAULT 0,
    x2           DOUBLE       NOT NULL DEFAULT 0 COMMENT 'SWIPE 终点 x',
    y2           DOUBLE       NOT NULL DEFAULT 0,
    duration_ms  INT          NOT NULL DEFAULT 300,
    key_code     INT          COMMENT 'KEY_EVENT keyCode',
    input_text   VARCHAR(512) COMMENT 'INPUT_EVENT text',
    INDEX idx_replay_steps_script (script_id),
    FOREIGN KEY (script_id) REFERENCES replay_scripts(id) ON DELETE CASCADE
);
```

- [ ] **Step 2: Apply schema change**

```bash
mysql -h 127.0.0.1 -P 3307 -u root -psync123 sync_platform \
  -e "$(grep -A 999 'replay_scripts' /Users/mt/sync-platform/sync-api/src/main/resources/schema.sql)"
```

Expected: no error output.

- [ ] **Step 3: Verify tables exist**

```bash
mysql -h 127.0.0.1 -P 3307 -u root -psync123 sync_platform \
  -e "SHOW TABLES LIKE 'replay%';"
```

Expected output:
```
+--------------------------------------+
| Tables_in_sync_platform (replay%)    |
+--------------------------------------+
| replay_scripts                       |
| replay_steps                         |
+--------------------------------------+
```

---

## Task 2: JPA entities and repositories

**Files:**
- Create: `sync-core/src/main/java/com/sync/core/entity/ReplayScript.java`
- Create: `sync-core/src/main/java/com/sync/core/entity/ReplayStep.java`
- Create: `sync-core/src/main/java/com/sync/core/repository/ReplayScriptRepository.java`
- Create: `sync-core/src/main/java/com/sync/core/repository/ReplayStepRepository.java`

- [ ] **Step 1: Create ReplayScript.java**

```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "replay_scripts")
public class ReplayScript {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String name;

    @Column(name = "device_udid", nullable = false, length = 64)
    private String deviceUdid;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
```

- [ ] **Step 2: Create ReplayStep.java**

```java
package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

@Data
@Entity
@Table(name = "replay_steps")
public class ReplayStep {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "script_id", nullable = false)
    private Long scriptId;

    @Column(name = "step_order", nullable = false)
    private int stepOrder;

    /** TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | INPUT_EVENT */
    @Column(nullable = false, length = 16)
    private String type;

    @Column(name = "text_target", length = 256)
    private String textTarget;

    /** base64 PNG/JPEG template for SIFT matching */
    @Column(name = "image_tpl", columnDefinition = "MEDIUMTEXT")
    private String imageTpl;

    @Column(name = "hint_x", nullable = false)
    private double hintX;

    @Column(name = "hint_y", nullable = false)
    private double hintY;

    @Column(name = "x2", nullable = false)
    private double x2;

    @Column(name = "y2", nullable = false)
    private double y2;

    @Column(name = "duration_ms", nullable = false)
    private int durationMs = 300;

    @Column(name = "key_code")
    private Integer keyCode;

    @Column(name = "input_text", length = 512)
    private String inputText;
}
```

- [ ] **Step 3: Create ReplayScriptRepository.java**

```java
package com.sync.core.repository;

import com.sync.core.entity.ReplayScript;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReplayScriptRepository extends JpaRepository<ReplayScript, Long> {
}
```

- [ ] **Step 4: Create ReplayStepRepository.java**

```java
package com.sync.core.repository;

import com.sync.core.entity.ReplayStep;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReplayStepRepository extends JpaRepository<ReplayStep, Long> {
    List<ReplayStep> findByScriptIdOrderByStepOrder(Long scriptId);
    void deleteByScriptId(Long scriptId);
}
```

- [ ] **Step 5: Build sync-core to check for compile errors**

```bash
cd /Users/mt/sync-platform && mvn install -pl sync-core -am -q 2>&1 | tail -20
```

Expected: `BUILD SUCCESS`

- [ ] **Step 6: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-core/src/main/java/com/sync/core/entity/ReplayScript.java \
        sync-core/src/main/java/com/sync/core/entity/ReplayStep.java \
        sync-core/src/main/java/com/sync/core/repository/ReplayScriptRepository.java \
        sync-core/src/main/java/com/sync/core/repository/ReplayStepRepository.java \
        sync-api/src/main/resources/schema.sql
git commit -m "feat: add replay_scripts/replay_steps schema and JPA entities"
```

---

## Task 3: SIFT endpoint in Python OCR service

**Files:**
- Modify: `sync-ocr/app/models.py`
- Modify: `sync-ocr/app/ocr_service.py`
- Modify: `sync-ocr/app/main.py`

- [ ] **Step 1: Add request/response models to models.py**

Append to `sync-ocr/app/models.py`:

```python
class FindTemplateRequest(BaseModel):
    image: str      # base64 full screenshot
    template: str   # base64 template (cropped icon/widget)


class FindTemplateResponse(BaseModel):
    found: bool
    x: float        # normalized center x (0~1)
    y: float        # normalized center y (0~1)
    score: float    # match confidence 0~1
```

- [ ] **Step 2: Add find_template() to OcrService**

Append method to `OcrService` class in `sync-ocr/app/ocr_service.py` (before the final newline):

```python
    def find_template(self, image_b64: str, template_b64: str) -> tuple:
        """
        使用 SIFT + FLANN 特征匹配在全图中定位模板图像，返回 (found, x, y, score)。
        x/y 为归一化坐标（0~1），score 为 good_matches / total_kp 比率（越高越好）。
        至少需要 4 个 good_matches 才认为成功（单应矩阵需要 4 点）。
        """
        image = self._decode(image_b64)
        template = self._decode(template_b64)

        h, w = image.shape[:2]
        th, tw = template.shape[:2]

        sift = cv2.SIFT_create()
        kp1, des1 = sift.detectAndCompute(template, None)
        kp2, des2 = sift.detectAndCompute(image, None)

        if des1 is None or des2 is None or len(kp1) < 4 or len(kp2) < 4:
            return False, 0.0, 0.0, 0.0

        index_params = dict(algorithm=1, trees=5)   # FLANN_INDEX_KDTREE=1
        search_params = dict(checks=50)
        flann = cv2.FlannBasedMatcher(index_params, search_params)
        matches = flann.knnMatch(des1, des2, k=2)

        # Lowe's ratio test
        good = [m for m, n in matches if m.distance < 0.7 * n.distance]
        if len(good) < 4:
            return False, 0.0, 0.0, 0.0

        score = len(good) / max(len(kp1), 1)

        # Estimate template center in full image via homography
        src_pts = np.float32([kp1[m.queryIdx].pt for m in good]).reshape(-1, 1, 2)
        dst_pts = np.float32([kp2[m.trainIdx].pt for m in good]).reshape(-1, 1, 2)
        M, mask = cv2.findHomography(src_pts, dst_pts, cv2.RANSAC, 5.0)
        if M is None:
            return False, 0.0, 0.0, 0.0

        # Project template center into full image
        cx_tpl = tw / 2.0
        cy_tpl = th / 2.0
        pt = np.float32([[cx_tpl, cy_tpl]]).reshape(-1, 1, 2)
        dst = cv2.perspectiveTransform(pt, M)
        cx, cy = dst[0][0]

        x_norm = float(cx) / w
        y_norm = float(cy) / h

        # Reject out-of-bounds
        if not (0.0 <= x_norm <= 1.0 and 0.0 <= y_norm <= 1.0):
            return False, 0.0, 0.0, 0.0

        return True, x_norm, y_norm, float(score)
```

- [ ] **Step 3: Add endpoint to main.py**

In `sync-ocr/app/main.py`, add import and endpoint.

Add to the import line at top:
```python
from app.models import (ClickRequest, ClickResponse, NearestTextRequest, NearestTextResponse,
                        ScanAllRequest, ScanAllResponse, OcrItem,
                        FindTemplateRequest, FindTemplateResponse)
```

Append endpoint at the end of `main.py`:

```python
@app.post("/ocr/find_template", response_model=FindTemplateResponse)
def find_template(body: FindTemplateRequest) -> FindTemplateResponse:
    """SIFT feature matching: locate a template image within a full screenshot."""
    t0 = time.time()
    try:
        found, x, y, score = _ocr.find_template(body.image, body.template)
        elapsed = int((time.time() - t0) * 1000)
        logger.info("find_template found=%s x=%.3f y=%.3f score=%.3f elapsed=%dms",
                    found, x, y, score, elapsed)
        return FindTemplateResponse(found=found, x=x, y=y, score=score)
    except ValueError as e:
        raise HTTPException(status_code=400, detail=str(e))
    except Exception as e:
        logger.error("find_template error: %s elapsed=%dms", e, int((time.time() - t0) * 1000), exc_info=True)
        raise HTTPException(status_code=500, detail="Template matching failed")
```

- [ ] **Step 4: Restart OCR service and test endpoint**

```bash
pkill -f "uvicorn app.main" 2>/dev/null; sleep 1
cd /Users/mt/sync-platform/sync-ocr && \
  nohup python -m uvicorn app.main:app --host 0.0.0.0 --port 8000 \
  > /tmp/sync-ocr.log 2>&1 &
sleep 3
curl -s http://localhost:8000/docs | grep -o 'find_template'
```

Expected: `find_template` appears in output.

- [ ] **Step 5: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-ocr/app/models.py sync-ocr/app/ocr_service.py sync-ocr/app/main.py
git commit -m "feat: add SIFT find_template endpoint to OCR service"
```

---

## Task 4: ReplayService + ReplayController in sync-api

**Files:**
- Create: `sync-api/src/main/java/com/sync/api/service/ReplayService.java`
- Create: `sync-api/src/main/java/com/sync/api/controller/ReplayController.java`
- Modify: `sync-core/src/main/java/com/sync/core/service/OcrProxyService.java`

- [ ] **Step 1: Add findTemplate() to OcrProxyService**

Append to `OcrProxyService.java` (before the last `}`):

```java
/**
 * SIFT 模板匹配：在全图中定位模板截图，返回归一化坐标。
 */
public FindTemplateResult findTemplate(String imageBase64, String templateBase64) {
    long start = System.currentTimeMillis();
    try {
        Map<String, Object> request = Map.of(
            "image",    imageBase64,
            "template", templateBase64
        );
        @SuppressWarnings("unchecked")
        Map<String, Object> response = restTemplate.postForObject(
            ocrServiceUrl + "/ocr/find_template", request, Map.class);
        if (response == null) return FindTemplateResult.notFound();
        boolean found = Boolean.TRUE.equals(response.get("found"));
        if (!found) return FindTemplateResult.notFound();
        double x = ((Number) response.get("x")).doubleValue();
        double y = ((Number) response.get("y")).doubleValue();
        double score = ((Number) response.get("score")).doubleValue();
        log.info("[OCR] find_template found=true x={} y={} score={} elapsed={}ms",
                x, y, score, System.currentTimeMillis() - start);
        return FindTemplateResult.found(x, y, score);
    } catch (Exception e) {
        log.error("OCR findTemplate failed: {} elapsed={}ms",
                e.getMessage(), System.currentTimeMillis() - start);
        return FindTemplateResult.notFound();
    }
}

@Data
public static class FindTemplateResult {
    private final boolean found;
    private final double x;
    private final double y;
    private final double score;

    public static FindTemplateResult found(double x, double y, double score) {
        return new FindTemplateResult(true, x, y, score);
    }

    public static FindTemplateResult notFound() {
        return new FindTemplateResult(false, 0, 0, 0);
    }
}
```

- [ ] **Step 2: Create ReplayService.java**

```java
package com.sync.api.service;

import com.sync.api.controller.ReplayController.CreateScriptRequest;
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ReplayStep;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ReplayStepRepository;
import com.sync.core.service.DeviceService;
import com.sync.core.service.OcrProxyService;
import com.sync.core.service.ScreenshotService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReplayService {

    private final ReplayScriptRepository scriptRepo;
    private final ReplayStepRepository   stepRepo;
    private final AdbCommandExecutor     adb;
    private final OcrProxyService        ocr;
    private final ScreenshotService      screenshot;
    private final DeviceService          deviceService;

    // ── CRUD ────────────────────────────────────────────────────────────────

    public ReplayScript createScript(CreateScriptRequest req) {
        ReplayScript script = new ReplayScript();
        script.setName(req.getName());
        script.setDeviceUdid(req.getDeviceUdid());
        script = scriptRepo.save(script);

        int order = 0;
        for (CreateScriptRequest.StepDto dto : req.getSteps()) {
            ReplayStep step = new ReplayStep();
            step.setScriptId(script.getId());
            step.setStepOrder(order++);
            step.setType(dto.getType());
            step.setTextTarget(dto.getTextTarget());
            step.setImageTpl(dto.getImageTpl());
            step.setHintX(dto.getHintX());
            step.setHintY(dto.getHintY());
            step.setX2(dto.getX2());
            step.setY2(dto.getY2());
            step.setDurationMs(dto.getDurationMs() > 0 ? dto.getDurationMs() : 300);
            step.setKeyCode(dto.getKeyCode());
            step.setInputText(dto.getInputText());
            stepRepo.save(step);
        }
        log.info("[Replay] Created script id={} name='{}' steps={}", script.getId(), script.getName(), order);
        return script;
    }

    public List<ReplayScript> listScripts() {
        return scriptRepo.findAll();
    }

    public void deleteScript(Long scriptId) {
        stepRepo.deleteByScriptId(scriptId);
        scriptRepo.deleteById(scriptId);
        log.info("[Replay] Deleted script id={}", scriptId);
    }

    // ── Replay execution ─────────────────────────────────────────────────────

    /**
     * Replays script on target device. Runs asynchronously so HTTP returns immediately.
     * Each step: screenshot → OCR/SIFT → ADB tap. Falls back to hint coords on failure.
     */
    @Async
    public void replayAsync(Long scriptId, String targetUdid) {
        List<ReplayStep> steps = stepRepo.findByScriptIdOrderByStepOrder(scriptId);
        var deviceOpt = deviceService.findByUdid(targetUdid);
        if (deviceOpt.isEmpty()) {
            log.error("[Replay] Device not found: {}", targetUdid);
            return;
        }
        int screenW = deviceOpt.get().getResolutionW();
        int screenH = deviceOpt.get().getResolutionH();

        log.info("[Replay] Start script={} device={} steps={}", scriptId, targetUdid, steps.size());

        for (ReplayStep step : steps) {
            try {
                executeStep(step, targetUdid, screenW, screenH);
                Thread.sleep(800); // settle time between steps
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                log.warn("[Replay] Interrupted at step {}", step.getStepOrder());
                break;
            } catch (Exception e) {
                log.error("[Replay] Step {} failed: {}", step.getStepOrder(), e.getMessage());
            }
        }
        log.info("[Replay] Finished script={} device={}", scriptId, targetUdid);
    }

    private void executeStep(ReplayStep step, String udid, int screenW, int screenH) throws Exception {
        log.info("[Replay] Step {} type={} target='{}'",
                step.getStepOrder(), step.getType(), step.getTextTarget());

        switch (step.getType()) {
            case "TAP_TEXT" -> {
                String img = screenshot.capture(udid);
                OcrProxyService.OcrClickResult res =
                    ocr.clickByText(img, step.getTextTarget(), step.getHintX(), step.getHintY());
                double tapX = res.isFound() ? res.getX() : step.getHintX();
                double tapY = res.isFound() ? res.getY() : step.getHintY();
                if (!res.isFound()) log.warn("[Replay] Text '{}' not found, using hint coords", step.getTextTarget());
                adb.tap(udid, tapX, tapY, screenW, screenH);
            }
            case "TAP_IMAGE" -> {
                String img = screenshot.capture(udid);
                OcrProxyService.FindTemplateResult res =
                    ocr.findTemplate(img, step.getImageTpl());
                double tapX = res.isFound() ? res.getX() : step.getHintX();
                double tapY = res.isFound() ? res.getY() : step.getHintY();
                if (!res.isFound()) log.warn("[Replay] Template not found, using hint coords");
                adb.tap(udid, tapX, tapY, screenW, screenH);
            }
            case "SWIPE" -> {
                int sx1 = (int) (step.getHintX() * screenW);
                int sy1 = (int) (step.getHintY() * screenH);
                int sx2 = (int) (step.getX2()    * screenW);
                int sy2 = (int) (step.getY2()    * screenH);
                runAdb(udid, "shell", "input", "swipe",
                    String.valueOf(sx1), String.valueOf(sy1),
                    String.valueOf(sx2), String.valueOf(sy2),
                    String.valueOf(step.getDurationMs()));
            }
            case "KEY_EVENT" -> {
                if (step.getKeyCode() != null) {
                    runAdb(udid, "shell", "input", "keyevent",
                        String.valueOf(step.getKeyCode()));
                }
            }
            case "INPUT_EVENT" -> {
                if (step.getInputText() != null) {
                    String escaped = step.getInputText().replace(" ", "%s");
                    runAdb(udid, "shell", "input", "text", escaped);
                }
            }
            default -> log.warn("[Replay] Unknown step type: {}", step.getType());
        }
    }

    private void runAdb(String udid, String... args) throws Exception {
        String[] full = new String[3 + args.length];
        full[0] = "adb"; full[1] = "-s"; full[2] = udid;
        System.arraycopy(args, 0, full, 3, args.length);
        Process proc = new ProcessBuilder(full).start();
        int exit = proc.waitFor();
        if (exit != 0) log.warn("adb exit={} cmd={}", exit, String.join(" ", full));
    }
}
```

- [ ] **Step 3: Create ReplayController.java**

```java
package com.sync.api.controller;

import com.sync.api.service.ReplayService;
import com.sync.core.entity.ReplayScript;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/replay")
@RequiredArgsConstructor
public class ReplayController {

    private final ReplayService replayService;

    /** List all scripts */
    @GetMapping("/scripts")
    public List<ReplayScript> listScripts() {
        return replayService.listScripts();
    }

    /** Save a new recorded script */
    @PostMapping("/scripts")
    public ReplayScript createScript(@RequestBody CreateScriptRequest req) {
        return replayService.createScript(req);
    }

    /** Delete a script and all its steps */
    @DeleteMapping("/scripts/{id}")
    public ResponseEntity<Void> deleteScript(@PathVariable Long id) {
        replayService.deleteScript(id);
        return ResponseEntity.noContent().build();
    }

    /** Trigger async replay of a script on a target device */
    @PostMapping("/scripts/{id}/replay")
    public ResponseEntity<Map<String, String>> startReplay(
            @PathVariable Long id,
            @RequestBody ReplayRequest req) {
        replayService.replayAsync(id, req.getTargetUdid());
        return ResponseEntity.ok(Map.of("status", "started", "scriptId", String.valueOf(id)));
    }

    // ── DTOs ────────────────────────────────────────────────────────────────

    @Data
    public static class CreateScriptRequest {
        private String name;
        private String deviceUdid;
        private List<StepDto> steps;

        @Data
        public static class StepDto {
            private String type;         // TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | INPUT_EVENT
            private String textTarget;
            private String imageTpl;     // base64
            private double hintX;
            private double hintY;
            private double x2;
            private double y2;
            private int    durationMs;
            private Integer keyCode;
            private String inputText;
        }
    }

    @Data
    public static class ReplayRequest {
        private String targetUdid;
    }
}
```

- [ ] **Step 4: Enable @Async in SyncApiApplication.java**

Read `sync-api/src/main/java/com/sync/api/SyncApiApplication.java` and add `@EnableAsync` if not present:

```java
import org.springframework.scheduling.annotation.EnableAsync;

@EnableAsync
@SpringBootApplication
public class SyncApiApplication { ... }
```

- [ ] **Step 5: Add findByUdid to DeviceService if missing**

Check `sync-core/src/main/java/com/sync/core/service/DeviceService.java` for `findByUdid`. If absent, add:

```java
public Optional<Device> findByUdid(String udid) {
    return deviceRepository.findByUdid(udid);
}
```

Also verify `DeviceRepository` has `findByUdid(String udid)`. If missing:
```java
Optional<Device> findByUdid(String udid);
```

- [ ] **Step 6: Build and verify**

```bash
cd /Users/mt/sync-platform && mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q 2>&1 | tail -20
```

Expected: `BUILD SUCCESS`

- [ ] **Step 7: Restart sync-api and smoke-test endpoints**

```bash
pkill -f 'sync-api' 2>/dev/null; sleep 2
nohup mvn -f /Users/mt/sync-platform/sync-api/pom.xml spring-boot:run \
  > /tmp/sync-api.log 2>&1 &
sleep 8
curl -s http://localhost:8080/api/replay/scripts
```

Expected: `[]`

- [ ] **Step 8: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-core/src/main/java/com/sync/core/service/OcrProxyService.java \
        sync-core/src/main/java/com/sync/core/service/DeviceService.java \
        sync-core/src/main/java/com/sync/core/repository/DeviceRepository.java \
        sync-api/src/main/java/com/sync/api/service/ReplayService.java \
        sync-api/src/main/java/com/sync/api/controller/ReplayController.java \
        sync-api/src/main/java/com/sync/api/SyncApiApplication.java
git commit -m "feat: add ReplayService + ReplayController with async step executor"
```

---

## Task 5: Frontend types and API client

**Files:**
- Modify: `sync-frontend/src/types/index.ts`
- Create: `sync-frontend/src/api/replay.ts`

- [ ] **Step 1: Add types to types/index.ts**

Append to `sync-frontend/src/types/index.ts`:

```ts
// ── Record & Replay ──────────────────────────────────────────────────────────

export type ReplayStepType = 'TAP_TEXT' | 'TAP_IMAGE' | 'SWIPE' | 'KEY_EVENT' | 'INPUT_EVENT'

export interface RecordedStep {
  type: ReplayStepType
  textTarget?: string
  imageTpl?: string    // base64, for TAP_IMAGE steps captured by user
  hintX: number
  hintY: number
  x2?: number
  y2?: number
  durationMs?: number
  keyCode?: number
  inputText?: string
}

export interface ReplayScript {
  id: number
  name: string
  deviceUdid: string
  createdAt: string
}

export interface CreateScriptRequest {
  name: string
  deviceUdid: string
  steps: RecordedStep[]
}
```

- [ ] **Step 2: Create sync-frontend/src/api/replay.ts**

```ts
import http from './http'
import type { ReplayScript, CreateScriptRequest } from '../types'

export const listScripts = (): Promise<ReplayScript[]> =>
  http.get<ReplayScript[]>('/replay/scripts').then(r => r.data)

export const createScript = (req: CreateScriptRequest): Promise<ReplayScript> =>
  http.post<ReplayScript>('/replay/scripts', req).then(r => r.data)

export const deleteScript = (id: number): Promise<void> =>
  http.delete(`/replay/scripts/${id}`).then(() => undefined)

export const startReplay = (id: number, targetUdid: string): Promise<void> =>
  http.post(`/replay/scripts/${id}/replay`, { targetUdid }).then(() => undefined)
```

- [ ] **Step 3: Verify TypeScript compiles**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx tsc --noEmit 2>&1 | head -30
```

Expected: no output (zero errors).

- [ ] **Step 4: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/types/index.ts sync-frontend/src/api/replay.ts
git commit -m "feat: add ReplayScript types and API client"
```

---

## Task 6: Record mode in ConsoleView.vue

**Files:**
- Modify: `sync-frontend/src/views/ConsoleView.vue`

This task adds a "录制" (Record) toggle to the status bar. When active, every resolved OCR tap and every swipe is appended to an in-memory `recordedSteps` buffer. A "保存脚本" (Save) button appears while recording to persist the buffer to the backend.

- [ ] **Step 1: Read current ConsoleView.vue to understand its structure**

Read the full file first. Key locations to modify:
- Template: status bar area (around line 17-31)
- Script imports (around line 83-90)
- Reactive state declarations
- `sendAction` function
- `handleOcrTap` function (append step after OCR resolves)

- [ ] **Step 2: Add record mode imports**

In ConsoleView.vue `<script setup>`, add to imports:

```ts
import { createScript, listScripts } from '../api/replay'
import type { RecordedStep, CreateScriptRequest } from '../types'
```

- [ ] **Step 3: Add record mode reactive state**

Add after the existing OCR-related state declarations:

```ts
// ── Record mode ─────────────────────────────────────────────────────────────
const recordMode    = ref(false)
const recordedSteps = ref<RecordedStep[]>([])
const saveScriptName = ref('')
const savingScript  = ref(false)
```

- [ ] **Step 4: Add record mode UI to template status bar**

In the template, after the OCR switch and tag (around line 27-28), add:

```html
<el-switch
  v-model="recordMode"
  active-text="录制"
  inactive-text=""
  style="margin-left: 12px"
  @change="onRecordModeChange"
/>
<el-tag v-if="recordMode" type="danger" size="small">
  录制中 ({{ recordedSteps.length }} 步)
</el-tag>
<template v-if="recordMode && recordedSteps.length > 0">
  <el-input
    v-model="saveScriptName"
    placeholder="脚本名称"
    style="width: 160px; margin-left: 8px"
    size="small"
  />
  <el-button
    type="primary"
    size="small"
    :loading="savingScript"
    @click="handleSaveScript"
  >
    保存脚本
  </el-button>
</template>
```

- [ ] **Step 5: Add record mode handlers**

Add these functions to the script section:

```ts
function onRecordModeChange(val: boolean) {
  if (!val) {
    // Stopped recording — clear buffer without saving
    recordedSteps.value = []
    saveScriptName.value = ''
  }
}

async function handleSaveScript() {
  if (!saveScriptName.value.trim()) {
    ElMessage.warning('请输入脚本名称')
    return
  }
  savingScript.value = true
  try {
    const req: CreateScriptRequest = {
      name:       saveScriptName.value.trim(),
      deviceUdid: masterUdid.value,
      steps:      recordedSteps.value,
    }
    await createScript(req)
    ElMessage.success(`脚本"${req.name}"已保存，共 ${req.steps.length} 步`)
    recordedSteps.value = []
    saveScriptName.value = ''
    recordMode.value = false
  } catch (e) {
    ElMessage.error('保存失败')
    console.error('[Record] save failed', e)
  } finally {
    savingScript.value = false
  }
}
```

- [ ] **Step 6: Capture TAP_TEXT steps after OCR resolves**

In `handleOcrTap`, after the block that logs a successful OCR detection (both cache-hit and A-path), add step capture. Find the existing line where `detected.found === true` and `send()` is called for the master tap. Add after the `send(...)` call for the master device:

```ts
// Record step if in record mode
if (recordMode.value && detected.found) {
  recordedSteps.value.push({
    type: 'TAP_TEXT',
    textTarget: detected.text,
    hintX,
    hintY,
  })
  console.log(`[Record] TAP_TEXT '${detected.text}' steps=${recordedSteps.value.length}`)
}
```

- [ ] **Step 7: Capture SWIPE steps in sendAction**

In `sendAction`, inside the swipe detection block (where `dist > 0.05` is checked), after the `send(...)` call for SWIPE, add:

```ts
if (recordMode.value) {
  recordedSteps.value.push({
    type: 'SWIPE',
    hintX: ocrHintX,
    hintY: ocrHintY,
    x2:   partial.x,
    y2:   partial.y,
    durationMs: 300,
  })
  console.log(`[Record] SWIPE steps=${recordedSteps.value.length}`)
}
```

- [ ] **Step 8: Verify TypeScript compiles**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx tsc --noEmit 2>&1 | head -30
```

Expected: no output.

- [ ] **Step 9: Manual smoke test**

1. `npm run dev` (already running or restart)
2. Open console page, enable OCR mode
3. Enable 录制 mode — tag shows "录制中 (0 步)"
4. Tap a text element on the master screen
5. Tag updates to "录制中 (1 步)"
6. Enter a script name, click 保存脚本
7. Check browser console: `[Record] TAP_TEXT '...'`
8. Check API: `curl -s http://localhost:8080/api/replay/scripts` — should show saved script

- [ ] **Step 10: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/ConsoleView.vue
git commit -m "feat: add record mode to ConsoleView — capture TAP_TEXT and SWIPE steps"
```

---

## Task 7: Script management — ReplayView.vue

**Files:**
- Create: `sync-frontend/src/views/ReplayView.vue`
- Modify: `sync-frontend/src/router/index.ts` (add route)
- Modify: `sync-frontend/src/App.vue` or nav component (add nav link)

- [ ] **Step 1: Find router file**

```bash
find /Users/mt/sync-platform/sync-frontend/src -name 'index.ts' | grep router
```

- [ ] **Step 2: Create ReplayView.vue**

```vue
<template>
  <div class="replay-view" style="padding: 24px">
    <div style="display: flex; align-items: center; margin-bottom: 16px; gap: 12px">
      <h2 style="margin: 0">回放脚本</h2>
      <el-button @click="loadScripts" :loading="loading" size="small">刷新</el-button>
    </div>

    <el-empty v-if="!loading && scripts.length === 0" description="暂无脚本，请在控制台录制" />

    <el-table v-else :data="scripts" style="width: 100%">
      <el-table-column prop="id" label="ID" width="80" />
      <el-table-column prop="name" label="脚本名称" />
      <el-table-column prop="deviceUdid" label="录制设备" />
      <el-table-column prop="createdAt" label="创建时间" width="180" />
      <el-table-column label="操作" width="280">
        <template #default="{ row }">
          <el-select
            v-model="targetUdids[row.id]"
            placeholder="选择回放设备"
            size="small"
            style="width: 140px; margin-right: 8px"
          >
            <el-option
              v-for="d in onlineDevices"
              :key="d.udid"
              :label="d.model || d.udid"
              :value="d.udid"
            />
          </el-select>
          <el-button
            type="primary"
            size="small"
            :disabled="!targetUdids[row.id]"
            :loading="replayingId === row.id"
            @click="handleReplay(row.id)"
          >
            回放
          </el-button>
          <el-button
            type="danger"
            size="small"
            style="margin-left: 4px"
            @click="handleDelete(row.id)"
          >
            删除
          </el-button>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { listScripts, deleteScript, startReplay } from '../api/replay'
import { getDevices } from '../api/devices'
import type { ReplayScript, Device } from '../types'

const scripts       = ref<ReplayScript[]>([])
const onlineDevices = ref<Device[]>([])
const loading       = ref(false)
const replayingId   = ref<number | null>(null)
const targetUdids   = ref<Record<number, string>>({})

onMounted(() => {
  loadScripts()
  loadDevices()
})

async function loadScripts() {
  loading.value = true
  try {
    scripts.value = await listScripts()
  } finally {
    loading.value = false
  }
}

async function loadDevices() {
  const devices = await getDevices()
  onlineDevices.value = devices.filter(d => d.status === 'online')
}

async function handleReplay(scriptId: number) {
  const udid = targetUdids.value[scriptId]
  if (!udid) return
  replayingId.value = scriptId
  try {
    await startReplay(scriptId, udid)
    ElMessage.success('回放已启动，请查看设备')
  } catch (e) {
    ElMessage.error('回放启动失败')
  } finally {
    replayingId.value = null
  }
}

async function handleDelete(scriptId: number) {
  await ElMessageBox.confirm('确定删除此脚本？', '删除确认', { type: 'warning' })
  await deleteScript(scriptId)
  ElMessage.success('已删除')
  await loadScripts()
}
</script>
```

- [ ] **Step 3: Add route**

Read the router file, then add:

```ts
{
  path: '/replay',
  name: 'replay',
  component: () => import('../views/ReplayView.vue'),
},
```

- [ ] **Step 4: Add nav link**

Find the nav component (likely `App.vue` or a sidebar component). Add a link:

```html
<router-link to="/replay">回放脚本</router-link>
```

- [ ] **Step 5: TypeScript check**

```bash
cd /Users/mt/sync-platform/sync-frontend && npx tsc --noEmit 2>&1 | head -30
```

Expected: no output.

- [ ] **Step 6: Manual test**

1. Navigate to `/replay`
2. Saved scripts appear in the table
3. Select a device, click 回放 — check `/tmp/sync-api.log` for `[Replay] Start script=...`
4. Delete a script — list updates

- [ ] **Step 7: Commit**

```bash
cd /Users/mt/sync-platform
git add sync-frontend/src/views/ReplayView.vue \
        sync-frontend/src/router/index.ts
git commit -m "feat: add ReplayView for script management and replay trigger"
```

---

## Verification Checklist

After all tasks complete:

- [ ] `curl -s http://localhost:8080/api/replay/scripts` returns `[]`
- [ ] Recording mode captures steps: console log shows `[Record] TAP_TEXT 'XXX'`
- [ ] Save script: POST to `/api/replay/scripts` stores rows in DB
- [ ] Replay trigger: `curl -X POST http://localhost:8080/api/replay/scripts/1/replay -H 'Content-Type: application/json' -d '{"targetUdid":"ARMR024115007923"}'` returns `{"status":"started",...}`
- [ ] Log shows `[Replay] Start script=1` and `[Replay] Step 0 type=TAP_TEXT`
- [ ] SIFT endpoint: `curl -s http://localhost:8000/docs | grep find_template` returns match
- [ ] TypeScript zero errors: `npx tsc --noEmit` exits 0
- [ ] Java build: `mvn install -pl sync-common,sync-gateway,sync-core,sync-api -am -q` exits 0
