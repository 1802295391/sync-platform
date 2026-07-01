package com.sync.api.controller;

import com.sync.api.service.ImageTempStore;
import com.sync.api.service.ReplayService;
import com.sync.api.service.ReplayStepLogService;
import com.sync.api.service.TestSuiteService;
import com.sync.core.entity.ReplayRound;
import com.sync.core.entity.ReplayRun;
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ReplayStep;
import com.sync.core.entity.ReplayStepLog;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/replay")
@RequiredArgsConstructor
public class ReplayController {

    private final ReplayService        replayService;
    private final ReplayStepLogService stepLogService;
    private final ImageTempStore       imageTempStore;
    private final TestSuiteService     suiteService;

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

    /** Update a saved script: replace its name + full step list */
    @PutMapping("/scripts/{id}")
    public ResponseEntity<ReplayScript> updateScript(@PathVariable Long id,
                                                     @RequestBody CreateScriptRequest req) {
        try {
            return ResponseEntity.ok(replayService.updateScript(id, req));
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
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
        String runId = UUID.randomUUID().toString();
        int repeat = Math.max(1, Math.min(req.getRepeatCount(), 100)); // clamp 1-100
        replayService.replayAsync(id, req.getTargetUdid(), runId, repeat);
        return ResponseEntity.ok(Map.of("status", "started", "scriptId", String.valueOf(id), "runId", runId));
    }

    /** Poll replay progress by runId */
    @GetMapping("/run/{runId}")
    public ResponseEntity<?> getRunStatus(@PathVariable String runId) {
        ReplayService.ReplayProgress p = replayService.getProgress(runId);
        if (p == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok(p);
    }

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

    /** Returns all steps for a script without executing them. */
    @GetMapping("/scripts/{scriptId}/steps")
    public List<ScriptStepDto> getScriptSteps(@PathVariable Long scriptId) {
        return replayService.listSteps(scriptId).stream()
                .map(ScriptStepDto::from)
                .toList();
    }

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

    // ── Task list / detail / stop / report ──────────────────────────────────

    /** List all replay tasks ordered by startedAt desc */
    @GetMapping("/tasks")
    public List<ReplayRun> listTasks() {
        return replayService.listRuns();
    }

    /** Get task detail with rounds */
    @GetMapping("/tasks/{runId}")
    public ResponseEntity<?> getTask(@PathVariable String runId) {
        return replayService.findRun(runId)
                .map(run -> {
                    List<ReplayRound> rounds = replayService.listRounds(runId);
                    Map<String, Object> result = new HashMap<>();
                    result.put("run", run);
                    result.put("rounds", rounds);
                    return ResponseEntity.ok(result);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    /** Stop a running task */
    @PostMapping("/tasks/{runId}/stop")
    public ResponseEntity<Map<String, String>> stopTask(@PathVariable String runId) {
        replayService.cancelRun(runId);
        return ResponseEntity.ok(Map.of("status", "stopping", "runId", runId));
    }

    /** Delete a task (run) and all its rounds and step logs */
    @DeleteMapping("/tasks/{runId}")
    public ResponseEntity<Void> deleteTask(@PathVariable String runId) {
        replayService.deleteRun(runId);
        return ResponseEntity.noContent().build();
    }

    /** Get task report: run + rounds + step logs per round */
    @GetMapping("/tasks/{runId}/report")
    public ResponseEntity<?> getReport(@PathVariable String runId) {
        return replayService.findRun(runId)
                .map(run -> {
                    List<ReplayRound> rounds = replayService.listRounds(runId);
                    List<ReplayStepLog> logs = stepLogService.getLogs(runId);
                    Map<String, Object> result = new HashMap<>();
                    result.put("run", run);
                    result.put("rounds", rounds);
                    result.put("logs", logs);
                    return ResponseEntity.ok(result);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    // ── 测试集 CRUD ──────────────────────────────────────────────────────────

    @GetMapping("/suites")
    public List<Map<String, Object>> listSuites() {
        return suiteService.listSuites().stream().map(s -> {
            Map<String, Object> m = new HashMap<>();
            m.put("id", s.getId());
            m.put("name", s.getName());
            m.put("createdAt", s.getCreatedAt());
            m.put("scriptCount", suiteService.scriptIdsOf(s.getId()).size());
            return m;
        }).toList();
    }

    @PostMapping("/suites")
    public Map<String, Object> createSuite(@RequestBody SuiteRequest req) {
        var s = suiteService.createSuite(req.getName(), req.getScriptIds());
        return Map.of("id", s.getId(), "name", s.getName());
    }

    @GetMapping("/suites/{id}")
    public ResponseEntity<Map<String, Object>> getSuite(@PathVariable Long id) {
        try {
            var s = suiteService.getSuite(id);
            Map<String, Object> m = new HashMap<>();
            m.put("id", s.getId());
            m.put("name", s.getName());
            m.put("createdAt", s.getCreatedAt());
            m.put("scriptIds", suiteService.scriptIdsOf(id));
            return ResponseEntity.ok(m);
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @PutMapping("/suites/{id}")
    public ResponseEntity<Void> updateSuite(@PathVariable Long id, @RequestBody SuiteRequest req) {
        try {
            suiteService.updateSuite(id, req.getName(), req.getScriptIds());
            return ResponseEntity.noContent().build();
        } catch (java.util.NoSuchElementException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @DeleteMapping("/suites/{id}")
    public ResponseEntity<Void> deleteSuite(@PathVariable Long id) {
        suiteService.deleteSuite(id);
        return ResponseEntity.noContent().build();
    }

    // ── 批量/并行回放 ──────────────────────────────────────────────────────────

    @PostMapping("/suites/{id}/run")
    public ResponseEntity<Map<String, String>> runSuite(@PathVariable Long id,
                                                        @RequestBody RunSuiteRequest req) {
        if (req.getTargetUdids() == null || req.getTargetUdids().isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        String suiteRunId = suiteService.runSuite(id, req.getTargetUdids());
        return ResponseEntity.ok(Map.of("suiteRunId", suiteRunId));
    }

    @GetMapping("/suite-runs")
    public List<com.sync.core.entity.SuiteRun> listSuiteRuns() {
        return suiteService.listSuiteRuns();
    }

    @GetMapping("/suite-runs/{suiteRunId}")
    public ResponseEntity<Map<String, Object>> getSuiteRun(@PathVariable String suiteRunId) {
        return suiteService.findSuiteRun(suiteRunId)
                .map(sr -> {
                    List<Map<String, Object>> devices = suiteService.deviceRunsOf(suiteRunId).stream()
                            .map(dr -> {
                                Map<String, Object> dm = new HashMap<>();
                                dm.put("deviceRun", dr);
                                dm.put("scriptRuns", suiteService.scriptRunsOf(suiteRunId, dr.getTargetUdid()));
                                return dm;
                            }).toList();
                    Map<String, Object> result = new HashMap<>();
                    result.put("suiteRun", sr);
                    result.put("devices", devices);
                    return ResponseEntity.ok(result);
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @PostMapping("/suite-runs/{suiteRunId}/stop")
    public ResponseEntity<Map<String, String>> stopSuiteRun(@PathVariable String suiteRunId) {
        suiteService.stopSuiteRun(suiteRunId);
        return ResponseEntity.ok(Map.of("status", "stopping", "suiteRunId", suiteRunId));
    }

    @DeleteMapping("/suite-runs/{suiteRunId}")
    public ResponseEntity<Void> deleteSuiteRun(@PathVariable String suiteRunId) {
        suiteService.deleteSuiteRun(suiteRunId);
        return ResponseEntity.noContent().build();
    }

    // ── DTOs ────────────────────────────────────────────────────────────────

    @Data
    public static class CreateScriptRequest {
        private String name;
        private String deviceUdid;
        private List<StepDto> steps;

        @Data
        public static class StepDto {
            private Long   id;           // 编辑路径用于按 id 保留 imageTpl;创建路径忽略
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
            private List<String> assertTexts;   // ASSERT step: list of expected texts
        }
    }

    @Data
    public static class ReplayRequest {
        private String targetUdid;
        private int    repeatCount = 1; // 回放次数，默认 1
    }

    @Data
    public static class SuiteRequest {
        private String     name;
        private List<Long> scriptIds;
    }

    @Data
    public static class RunSuiteRequest {
        private List<String> targetUdids;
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
}
