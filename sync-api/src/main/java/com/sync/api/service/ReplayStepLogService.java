package com.sync.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.core.diagnosis.DiagnosisResult;
import com.sync.core.entity.ReplayStepLog;
import com.sync.core.repository.ReplayStepLogRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.LocalDateTime;
import java.util.Collections;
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
    public void pushAndSave(String runId, int stepIdx, int roundIdx,
                            String actionType,
                            String params, String status, int durationMs,
                            LocalDateTime executedAt,
                            String beforeImg, String afterImg,
                            List<String> debugLog, String failureImg,
                            DiagnosisResult diag) {
        // 1. Persist text metadata (+ permanent failure screenshot if any)
        ReplayStepLog entry = new ReplayStepLog();
        entry.setRunId(runId);
        entry.setStepIdx(stepIdx);
        entry.setRoundIdx(roundIdx);
        entry.setActionType(actionType);
        entry.setParams(params);
        entry.setStatus(status);
        entry.setDurationMs(durationMs);
        entry.setExecutedAt(executedAt);
        if (debugLog != null && !debugLog.isEmpty()) {
            entry.setDebugLog(String.join("\n", debugLog));
        }
        if (failureImg != null && !failureImg.isEmpty()) {
            entry.setFailureImg(failureImg);
        }
        if (diag != null) {
            entry.setDiagCategory(diag.getCategory().name());
            entry.setDiagBucket(diag.getBucket().name());
            entry.setDiagConfidence(diag.getConfidence());
            entry.setDiagExplanation(diag.getExplanation());
            entry.setDiagSuggestion(diag.getSuggestion());
        }
        logRepo.save(entry);

        // 2. Push full payload via SSE (images included)
        SseEmitter emitter = emitters.get(runId);
        if (emitter == null) return;
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("runId",       runId);
            payload.put("stepIdx",     stepIdx);
            payload.put("roundIdx",    roundIdx);
            payload.put("actionType",  actionType);
            payload.put("params",      params != null ? params : "");
            payload.put("status",      status);
            payload.put("durationMs",  durationMs);
            payload.put("executedAt",  executedAt.toString());
            payload.put("beforeImg",   beforeImg != null ? beforeImg : "");
            payload.put("afterImg",    afterImg  != null ? afterImg  : "");
            payload.put("failureImg",  failureImg != null ? failureImg : "");
            payload.put("debugLog",    debugLog  != null ? debugLog  : Collections.emptyList());
            if (diag != null) {
                payload.put("diagCategory",    diag.getCategory().name());
                payload.put("diagBucket",      diag.getBucket().name());
                payload.put("diagConfidence",  diag.getConfidence());
                payload.put("diagExplanation", diag.getExplanation());
                payload.put("diagSuggestion",  diag.getSuggestion());
            }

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
        return logRepo.findByRunIdOrderByRoundIdxAscStepIdxAsc(runId);
    }
}
