package com.sync.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.api.controller.ReplayController.CreateScriptRequest;
import com.sync.api.util.ImageUtils;
import com.sync.core.entity.ReplayRound;
import com.sync.core.entity.ReplayRun;
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ReplayStep;
import com.sync.core.repository.ReplayRoundRepository;
import com.sync.core.repository.ReplayRunRepository;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ReplayStepLogRepository;
import com.sync.core.repository.ReplayStepRepository;
import com.sync.core.service.DeviceService;
import com.sync.core.service.OcrProxyService;
import com.sync.core.service.ScreenshotService;
import com.sync.core.vlm.VlmLocateRequest;
import com.sync.core.vlm.VlmLocateResult;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class ReplayService {

    private final ReplayScriptRepository scriptRepo;
    private final ReplayStepRepository   stepRepo;
    private final ReplayRunRepository    runRepo;
    private final ReplayRoundRepository  roundRepo;
    private final ReplayStepLogRepository stepLogRepo;
    private final AdbCommandExecutor     adb;
    private final OcrProxyService        ocr;
    private final ScreenshotService      screenshot;
    private final DeviceService          deviceService;
    private final ReplayStepLogService   stepLogService;
    private final ImageTempStore         imageTempStore;
    private final ObjectMapper           objectMapper;
    private final DiagnosisService       diagnosisService;
    private final VlmLocator             vlmLocator;

    @Autowired
    public ReplayService(ReplayScriptRepository scriptRepo, ReplayStepRepository stepRepo,
                         ReplayRunRepository runRepo, ReplayRoundRepository roundRepo,
                         ReplayStepLogRepository stepLogRepo, AdbCommandExecutor adb,
                         OcrProxyService ocr, ScreenshotService screenshot,
                         DeviceService deviceService, ReplayStepLogService stepLogService,
                         ImageTempStore imageTempStore, ObjectMapper objectMapper,
                         DiagnosisService diagnosisService, VlmLocator vlmLocator) {
        this.scriptRepo = scriptRepo;
        this.stepRepo = stepRepo;
        this.runRepo = runRepo;
        this.roundRepo = roundRepo;
        this.stepLogRepo = stepLogRepo;
        this.adb = adb;
        this.ocr = ocr;
        this.screenshot = screenshot;
        this.deviceService = deviceService;
        this.stepLogService = stepLogService;
        this.imageTempStore = imageTempStore;
        this.objectMapper = objectMapper;
        this.diagnosisService = diagnosisService;
        this.vlmLocator = vlmLocator;
    }

    private final Map<String, ReplayProgress> runProgress  = new ConcurrentHashMap<>();
    private final Set<String>                 cancelledRuns = Collections.newSetFromMap(new ConcurrentHashMap<>());

    @Value("${adb.path:adb}")
    private String adbPath;

    @Data
    public static class ReplayProgress {
        private final String runId;
        private final long   scriptId;
        private final String targetUdid;
        private final String status;       // running | done | error
        private final int    totalSteps;
        private final int    currentStep;  // 0-based; -1 = not started
        private final String currentStepDesc;
    }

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
            if (dto.getAssertTexts() != null) {
                try {
                    step.setAssertTexts(objectMapper.writeValueAsString(dto.getAssertTexts()));
                } catch (Exception e) {
                    throw new IllegalArgumentException(
                            "Failed to serialize assertTexts: " + e.getMessage(), e);
                }
            }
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

    public List<ReplayStep> listSteps(Long scriptId) {
        return stepRepo.findByScriptIdOrderByStepOrder(scriptId);
    }

    @org.springframework.transaction.annotation.Transactional
    public ReplayScript updateScript(Long id, CreateScriptRequest req) {
        ReplayScript script = scriptRepo.findById(id).orElseThrow();

        // 按 step id 保留旧 imageTpl(查询 DTO 剔除了该大字段,前端不会回传)
        java.util.Map<Long, String> imgById = new java.util.HashMap<>();
        for (ReplayStep s : stepRepo.findByScriptIdOrderByStepOrder(id)) {
            if (s.getImageTpl() != null) imgById.put(s.getId(), s.getImageTpl());
        }

        stepRepo.deleteByScriptId(id);

        int order = 0;
        for (CreateScriptRequest.StepDto dto : req.getSteps()) {
            ReplayStep step = new ReplayStep();
            step.setScriptId(id);
            step.setStepOrder(order++);
            step.setType(dto.getType());
            step.setTextTarget(dto.getTextTarget());
            String img = dto.getImageTpl();
            if ((img == null || img.isBlank()) && dto.getId() != null) {
                img = imgById.get(dto.getId());
            }
            step.setImageTpl(img);
            step.setHintX(dto.getHintX());
            step.setHintY(dto.getHintY());
            step.setX2(dto.getX2());
            step.setY2(dto.getY2());
            step.setDurationMs(dto.getDurationMs() > 0 ? dto.getDurationMs() : 300);
            step.setKeyCode(dto.getKeyCode());
            step.setInputText(dto.getInputText());
            if (dto.getAssertTexts() != null) {
                try {
                    step.setAssertTexts(objectMapper.writeValueAsString(dto.getAssertTexts()));
                } catch (Exception e) {
                    throw new IllegalArgumentException(
                            "Failed to serialize assertTexts: " + e.getMessage(), e);
                }
            }
            stepRepo.save(step);
        }
        if (req.getName() != null) script.setName(req.getName());
        script = scriptRepo.save(script);
        log.info("[Replay] Updated script id={} name='{}' steps={}", id, script.getName(), order);
        return script;
    }

    // ── Replay execution ─────────────────────────────────────────────────────

    /** Cancel a running replay. The async loop checks this set before each round/step. */
    public void cancelRun(String runId) {
        cancelledRuns.add(runId);
        log.info("[Replay] Cancel requested for runId={}", runId);
    }

    public List<ReplayRun> listRuns() {
        return runRepo.findAllByOrderByStartedAtDesc();
    }

    public java.util.Optional<ReplayRun> findRun(String runId) {
        return runRepo.findByRunId(runId);
    }

    public List<ReplayRound> listRounds(String runId) {
        return roundRepo.findByRunIdOrderByRoundIdx(runId);
    }

    /** Delete a replay run and all its rounds and step logs. */
    public void deleteRun(String runId) {
        cancelledRuns.remove(runId);
        runProgress.remove(runId);
        stepLogRepo.deleteByRunId(runId);
        roundRepo.deleteByRunId(runId);
        runRepo.deleteByRunId(runId);
        log.info("[Replay] Deleted run runId={}", runId);
    }

    @Async
    public void replayAsync(Long scriptId, String targetUdid, String runId, int repeatCount) {
        executeScriptRun(scriptId, targetUdid, runId, null, repeatCount);
    }

    public String executeScriptRun(Long scriptId, String targetUdid, String runId,
                                   String suiteRunId, int repeatCount) {
        List<ReplayStep> steps = stepRepo.findByScriptIdOrderByStepOrder(scriptId);
        var deviceOpt = deviceService.findByUdid(targetUdid);

        // ── Create the ReplayRun record ──────────────────────────────────────
        ReplayScript script = scriptRepo.findById(scriptId).orElse(null);
        String scriptName = (script != null) ? script.getName() : String.valueOf(scriptId);

        ReplayRun run = new ReplayRun();
        run.setRunId(runId);
        run.setScriptId(scriptId);
        run.setScriptName(scriptName);
        run.setTargetUdid(targetUdid);
        run.setRepeatCount(repeatCount);
        run.setStatus("running");
        run.setStartedAt(LocalDateTime.now());
        run.setSuiteRunId(suiteRunId);   // 单脚本回放时为 null
        runRepo.save(run);

        if (deviceOpt.isEmpty()) {
            log.error("[Replay] Device not found: {}", targetUdid);
            run.setStatus("error");
            run.setFinishedAt(LocalDateTime.now());
            runRepo.save(run);
            runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                    "error", 0, -1, "device not found"));
            stepLogService.pushDone(runId);
            return "error";
        }
        int screenW = deviceOpt.get().getResolutionW();
        int screenH = deviceOpt.get().getResolutionH();
        // 多次回放时跳过截图存储，避免内存堆积
        boolean saveScreenshots = (repeatCount == 1);
        int total = steps.size() * repeatCount;

        log.info("[Replay] Start runId={} script={} device={} steps={} repeat={}", runId, scriptId, targetUdid, steps.size(), repeatCount);
        runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                "running", total, -1, "starting"));

        String finalStatus = "done";

        outer:
        for (int round = 0; round < repeatCount; round++) {
            // Check cancellation before each round
            if (cancelledRuns.contains(runId)) {
                log.info("[Replay] Cancelled before round {} runId={}", round, runId);
                finalStatus = "stopped";
                break;
            }

            if (repeatCount > 1) log.info("[Replay] Round {}/{} runId={}", round + 1, repeatCount, runId);

            // ── Create ReplayRound record ────────────────────────────────────
            ReplayRound roundRecord = new ReplayRound();
            roundRecord.setRunId(runId);
            roundRecord.setRoundIdx(round);
            roundRecord.setStatus("running");
            roundRecord.setStartedAt(LocalDateTime.now());
            roundRepo.save(roundRecord);

            boolean roundFailed = false;
            String  roundFailReason = null;

            for (int i = 0; i < steps.size(); i++) {
                // Check cancellation before each step
                if (cancelledRuns.contains(runId)) {
                    log.info("[Replay] Cancelled at step {} round {} runId={}", i, round, runId);
                    finalStatus = "stopped";
                    roundFailed = true;
                    roundFailReason = "已终止";
                    break outer;
                }

                ReplayStep step = steps.get(i);
                int globalIdx = round * steps.size() + i;
                String desc = (repeatCount > 1 ? "第" + (round + 1) + "轮 " : "")
                        + step.getType()
                        + (step.getTextTarget() != null ? " \"" + step.getTextTarget() + "\"" : "");
                runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                        "running", total, globalIdx, desc));

                boolean isWait   = "WAIT".equals(step.getType());
                boolean isAssert = "ASSERT".equals(step.getType());
                String  beforeImg   = "";
                String  afterImg    = "";
                String  failureImg  = "";
                com.sync.core.diagnosis.DiagnosisResult diagnosis = null;
                String  stepStatus  = "ok";
                LocalDateTime executedAt = LocalDateTime.now();
                long t0 = System.currentTimeMillis();

                // 多次回放时跳过截图，避免内存堆积
                String rawBefore = "";
                if (saveScreenshots && !isWait && !isAssert) {
                    try {
                        rawBefore = screenshot.getBase64Png(targetUdid);
                        beforeImg = ImageUtils.resizeToThumbnail(rawBefore);
                        imageTempStore.store(runId, globalIdx, "before", rawBefore);
                    } catch (Exception e) {
                        log.warn("[Replay] before-screenshot failed at step {}: {}", globalIdx, e.getMessage());
                    }
                }

                List<String> debugLog = new ArrayList<>();
                Exception stepException = null;
                try {
                    double[] tapCoord = executeStep(step, targetUdid, screenW, screenH, rawBefore, debugLog);
                    if (saveScreenshots && tapCoord != null && !rawBefore.isEmpty()) {
                        log.info("[Replay] Annotating before-img step={} coord=({},{})", globalIdx, tapCoord[0], tapCoord[1]);
                        String annotated = ImageUtils.annotateClick(rawBefore, tapCoord[0], tapCoord[1]);
                        beforeImg = ImageUtils.resizeToThumbnail(annotated);
                        imageTempStore.store(runId, globalIdx, "before", annotated);
                    } else if (saveScreenshots) {
                        log.warn("[Replay] Skip annotation step={} tapCoord={} rawBeforeEmpty={}", globalIdx, tapCoord, rawBefore.isEmpty());
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    log.warn("[Replay] Interrupted at step {}", step.getStepOrder());
                    roundFailed = true;
                    roundFailReason = "线程中断";
                    finalStatus = "error";
                    roundRecord.setStatus("failed");
                    roundRecord.setFailReason(roundFailReason);
                    roundRecord.setFinishedAt(LocalDateTime.now());
                    roundRepo.save(roundRecord);
                    run.setFailedRounds(run.getFailedRounds() + 1);
                    run.setStatus("error");
                    run.setFinishedAt(LocalDateTime.now());
                    runRepo.save(run);
                    runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                            "error", total, globalIdx, "interrupted"));
                    stepLogService.pushDone(runId);
                    return "error";
                } catch (Exception e) {
                    stepStatus = "error";
                    stepException = e;
                    debugLog.add("❌ " + e.getMessage());
                    log.error("[Replay] Step {} failed: {}", step.getStepOrder(), e.getMessage());
                    // 重试已用尽后的最终失败现场截图 —— 永久存储，无视 saveScreenshots
                    try {
                        String rawFail = screenshot.getBase64Png(targetUdid);
                        failureImg = ImageUtils.resizeToWidth(rawFail, 720, 0.75f);
                        debugLog.add("📸 已保存失败现场截图");
                        // 旁路 AI 诊断:用原图(rawFail)整屏 OCR,失败不影响回放
                        diagnosis = diagnosisService.diagnose(
                                rawFail, step, e,
                                debugLog.isEmpty() ? java.util.List.of()
                                                   : java.util.List.copyOf(debugLog));
                        if (diagnosis != null) {
                            debugLog.add("🔍 诊断: " + diagnosis.getBucket()
                                    + "/" + diagnosis.getCategory()
                                    + " (" + diagnosis.getConfidence() + ") "
                                    + diagnosis.getSuggestion());
                        }
                    } catch (Exception se) {
                        log.warn("[Replay] failure-screenshot failed at step {}: {}", globalIdx, se.getMessage());
                    }
                }

                if (saveScreenshots && !isWait && !isAssert) {
                    try {
                        Thread.sleep(600);
                        String rawAfter = screenshot.getBase64Png(targetUdid);
                        afterImg = ImageUtils.resizeToThumbnail(rawAfter);
                        imageTempStore.store(runId, globalIdx, "after", rawAfter);
                        Thread.sleep(200);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        roundFailed = true; roundFailReason = "线程中断"; finalStatus = "error";
                        roundRecord.setStatus("failed"); roundRecord.setFailReason(roundFailReason);
                        roundRecord.setFinishedAt(LocalDateTime.now()); roundRepo.save(roundRecord);
                        run.setFailedRounds(run.getFailedRounds() + 1);
                        run.setStatus("error"); run.setFinishedAt(LocalDateTime.now()); runRepo.save(run);
                        runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                                "error", total, globalIdx, "interrupted"));
                        stepLogService.pushDone(runId);
                        return "error";
                    } catch (Exception e) {
                        log.warn("[Replay] after-screenshot failed at step {}: {}", globalIdx, e.getMessage());
                    }
                } else if (!saveScreenshots && !isWait && !isAssert) {
                    // 多次回放无截图时仍保留操作后 settle 等待
                    try { Thread.sleep(800); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        finalStatus = "stopped";
                        roundFailed = true; roundFailReason = "已终止";
                        break outer;
                    }
                }

                int durationMs = (int) (System.currentTimeMillis() - t0);
                stepLogService.pushAndSave(runId, globalIdx, round,
                        mapActionType(step.getType()),
                        buildParams(step), stepStatus, durationMs, executedAt, beforeImg, afterImg, debugLog, failureImg, diagnosis);

                if (stepException != null) {
                    roundFailed = true;
                    roundFailReason = stepException.getMessage();
                    finalStatus = "error";
                    runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                            "error", total, globalIdx, stepException.getMessage()));
                    break; // end this round, let the outer loop handle cleanup
                }
            }

            // ── Finish round record ──────────────────────────────────────────
            if (roundFailed) {
                roundRecord.setStatus("failed");
                roundRecord.setFailReason(roundFailReason);
                run.setFailedRounds(run.getFailedRounds() + 1);
            } else {
                roundRecord.setStatus("passed");
                run.setPassedRounds(run.getPassedRounds() + 1);
            }
            roundRecord.setFinishedAt(LocalDateTime.now());
            roundRepo.save(roundRecord);
            runRepo.save(run);

            // Stop immediately if a fatal step failed
            if (roundFailed && !"stopped".equals(finalStatus)) {
                break;
            }
        }

        // ── Finish run record ────────────────────────────────────────────────
        cancelledRuns.remove(runId);
        run.setStatus(finalStatus);
        run.setFinishedAt(LocalDateTime.now());
        runRepo.save(run);

        runProgress.put(runId, new ReplayProgress(runId, scriptId, targetUdid,
                finalStatus, total, total, finalStatus));
        stepLogService.pushDone(runId);
        log.info("[Replay] Finished runId={} script={} device={} status={}", runId, scriptId, targetUdid, finalStatus);
        return finalStatus;
    }

    public ReplayProgress getProgress(String runId) {
        return runProgress.get(runId);
    }

    /** Returns the normalized tap coordinate [x, y] if a tap was performed, otherwise null. */
    double[] executeStep(ReplayStep step, String udid, int screenW, int screenH,
                         String preCapture, List<String> dbg) throws Exception {
        log.info("[Replay] Step {} type={} target='{}'",
                step.getStepOrder(), step.getType(), step.getTextTarget());

        switch (step.getType()) {
            case "TAP_TEXT" -> {
                String target = step.getTextTarget();
                dbg.add("目标文字: \"" + target + "\"  hint=(" +
                        fmt(step.getHintX()) + ", " + fmt(step.getHintY()) + ")");
                // 三级逐级放宽：局部严格 → 全图宽松唯一采纳 → 全图最宽松取最近
                OcrProxyService.ClickOptions[] tiers = {
                        OcrProxyService.ClickOptions.strict(),
                        OcrProxyService.ClickOptions.loose(),
                        OcrProxyService.ClickOptions.widest(),
                };
                String[] tierDesc = {"局部严格", "全图宽松", "全图保底"};
                OcrProxyService.OcrClickResult res = OcrProxyService.OcrClickResult.notFound();
                String latestImage = null;
                for (int attempt = 1; attempt <= tiers.length; attempt++) {
                    boolean reused = attempt == 1 && preCapture != null && !preCapture.isEmpty();
                    String img = reused ? preCapture : screenshot.getBase64Png(udid);
                    latestImage = img;
                    dbg.add("尝试 " + attempt + "/" + tiers.length + " [" + tierDesc[attempt - 1] + "]"
                            + "  截图=" + (reused ? "复用" : "新截图"));
                    res = ocr.clickByText(img, target, step.getHintX(), step.getHintY(), tiers[attempt - 1]);
                    if (res.isFound()) {
                        double dx = res.getX() - step.getHintX();
                        double dy = res.getY() - step.getHintY();
                        dbg.add("✅ 找到文字  点击坐标=(" + fmt(res.getX()) + ", " + fmt(res.getY()) + ")"
                                + "  → 像素(" + (int)(res.getX()*screenW) + ", " + (int)(res.getY()*screenH) + ")"
                                + "  偏移(Δx=" + fmt(dx) + " Δy=" + fmt(dy) + ")");
                        break;
                    }
                    dbg.add("⚠ 未找到文字 \"" + target + "\"（" + tierDesc[attempt - 1] + "档未命中）");
                    log.warn("[Replay] Text '{}' not found (attempt {}/{} {})",
                            target, attempt, tiers.length, tierDesc[attempt - 1]);
                    if (attempt < tiers.length) Thread.sleep(1200);
                }
                if (!res.isFound()) {
                    if (latestImage == null || latestImage.isEmpty()) {
                        latestImage = screenshot.getBase64Png(udid);
                    }
                    VlmLocateRequest request = new VlmLocateRequest(
                            step.getType(), target, "点击文字为「" + target + "」的可交互控件", latestImage,
                            new VlmLocateRequest.ScreenInfo(screenW, screenH),
                            new VlmLocateRequest.Point(step.getHintX(), step.getHintY()),
                            List.of(), null, null);
                    VlmLocator.LocateDecision decision = vlmLocator.locate(request);
                    if (decision.accepted() && decision.result().isPresent()) {
                        VlmLocateResult vlmResult = decision.result().get();
                        VlmLocateRequest.Point point = vlmResult.clickPoint();
                        dbg.add("VLM provider=" + vlmResult.provider()
                                + " confidence=" + fmt(vlmResult.confidence())
                                + " reason=" + decision.reason());
                        dbg.add("✅ VLM 点击坐标=(" + fmt(point.x()) + ", " + fmt(point.y()) + ")");
                        adb.tap(udid, point.x(), point.y(), screenW, screenH);
                        return new double[]{point.x(), point.y()};
                    }
                    StringBuilder rejection = new StringBuilder("VLM rejected reason=").append(decision.reason());
                    decision.result().ifPresent(candidate -> {
                        rejection.append(" provider=").append(candidate.provider())
                                .append(" confidence=").append(fmt(candidate.confidence()));
                        if (candidate.boundingBox() != null) {
                            VlmLocateRequest.BoundingBox box = candidate.boundingBox();
                            rejection.append(" bbox=(").append(fmt(box.left())).append(", ")
                                    .append(fmt(box.top())).append(", ").append(fmt(box.right())).append(", ")
                                    .append(fmt(box.bottom())).append(")");
                        }
                        if (candidate.clickPoint() != null) {
                            VlmLocateRequest.Point point = candidate.clickPoint();
                            rejection.append(" click=(").append(fmt(point.x())).append(", ")
                                    .append(fmt(point.y())).append(")");
                        }
                    });
                    dbg.add(rejection.toString());
                    throw new OcrTextNotFoundException(
                            "文字 \"" + target + "\" 未找到，已重试 3 次");
                }
                adb.tap(udid, res.getX(), res.getY(), screenW, screenH);
                return new double[]{res.getX(), res.getY()};
            }
            case "TAP_IMAGE" -> {
                String img = (preCapture != null && !preCapture.isEmpty())
                        ? preCapture : screenshot.getBase64Png(udid);
                OcrProxyService.FindTemplateResult res =
                    ocr.findTemplate(img, step.getImageTpl());
                if (res.isFound()) {
                    dbg.add("✅ 模板匹配成功  score=" + fmt(res.getScore())
                            + "  点击坐标=(" + fmt(res.getX()) + ", " + fmt(res.getY()) + ")"
                            + "  → 像素(" + (int)(res.getX()*screenW) + ", " + (int)(res.getY()*screenH) + ")");
                } else {
                    dbg.add("⚠ 模板未匹配  使用 hint 坐标=(" + fmt(step.getHintX()) + ", " + fmt(step.getHintY()) + ")");
                    log.warn("[Replay] Template not found, using hint coords");
                }
                double tapX = res.isFound() ? res.getX() : step.getHintX();
                double tapY = res.isFound() ? res.getY() : step.getHintY();
                adb.tap(udid, tapX, tapY, screenW, screenH);
                return new double[]{tapX, tapY};
            }
            case "SWIPE" -> {
                int sx1 = (int) (step.getHintX() * screenW);
                int sy1 = (int) (step.getHintY() * screenH);
                int sx2 = (int) (step.getX2()    * screenW);
                int sy2 = (int) (step.getY2()    * screenH);
                dbg.add("滑动 (" + sx1 + "," + sy1 + ") → (" + sx2 + "," + sy2 + ")  " + step.getDurationMs() + "ms");
                runAdb(udid, "shell", "input", "swipe",
                    String.valueOf(sx1), String.valueOf(sy1),
                    String.valueOf(sx2), String.valueOf(sy2),
                    String.valueOf(step.getDurationMs()));
                return new double[]{step.getHintX(), step.getHintY()};
            }
            case "KEY_EVENT" -> {
                if (step.getKeyCode() != null) {
                    dbg.add("按键 keycode=" + step.getKeyCode());
                    runAdb(udid, "shell", "input", "keyevent",
                        String.valueOf(step.getKeyCode()));
                }
            }
            case "LONG_PRESS" -> {
                int lpx = (int) (step.getHintX() * screenW);
                int lpy = (int) (step.getHintY() * screenH);
                int dur = step.getDurationMs() > 0 ? step.getDurationMs() : 800;
                dbg.add("长按 (" + lpx + "," + lpy + ")  " + dur + "ms");
                runAdb(udid, "shell", "input", "swipe",
                        String.valueOf(lpx), String.valueOf(lpy),
                        String.valueOf(lpx), String.valueOf(lpy),
                        String.valueOf(dur));
                return new double[]{step.getHintX(), step.getHintY()};
            }
            case "INPUT_EVENT" -> {
                if (step.getInputText() != null) {
                    dbg.add("输入文本: \"" + step.getInputText() + "\"");
                    String escaped = step.getInputText().replace(" ", "%s");
                    runAdb(udid, "shell", "input", "text", escaped);
                }
            }
            case "WAIT" -> {
                int ms = Math.max(0, step.getDurationMs());
                dbg.add("等待 " + ms + "ms");
                log.info("[Replay] Wait {}ms", ms);
                Thread.sleep(ms);
            }
            case "ASSERT" -> {
                if (step.getAssertTexts() == null || step.getAssertTexts().isEmpty()) {
                    throw new IllegalArgumentException("ASSERT step missing assertTexts");
                }
                Thread.sleep(1500); // 等页面动画/跳转稳定
                String img = screenshot.getBase64Png(udid);
                List<OcrProxyService.ScanAllItem> allItems = ocr.scanAll(img);
                List<String> found = allItems.stream()
                        .map(OcrProxyService.ScanAllItem::getText)
                        .toList();
                dbg.add("页面文字(" + found.size() + "条): " + String.join(" | ", found));
                // 将所有 OCR 分块拼成整串，避免期望文字跨块时逐条 contains 失败
                String fullText = String.join("", found);
                List<String> expected;
                try {
                    expected = objectMapper.readValue(
                            step.getAssertTexts(), new TypeReference<List<String>>() {});
                } catch (Exception e) {
                    throw new IllegalArgumentException(
                            "ASSERT step has invalid assertTexts JSON: " + step.getAssertTexts(), e);
                }
                List<String> missing = expected.stream()
                        .filter(t -> !fullText.contains(t))
                        .toList();
                if (!missing.isEmpty()) {
                    dbg.add("❌ 断言缺失: " + String.join(", ", missing));
                    throw new AssertionFailedException(
                            "断言失败，未找到: " + String.join(", ", missing));
                }
                dbg.add("✅ 断言通过: " + String.join(", ", expected));
                log.info("[Replay] ASSERT passed: {}", String.join(", ", expected));
            }
            default -> log.warn("[Replay] Unknown step type: {}", step.getType());
        }
        return null;
    }

    private static String fmt(double v) {
        return String.format("%.3f", v);
    }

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

    private void runAdb(String udid, String... args) throws Exception {
        String[] full = new String[3 + args.length];
        full[0] = adbPath; full[1] = "-s"; full[2] = udid;
        System.arraycopy(args, 0, full, 3, args.length);
        Process proc = new ProcessBuilder(full).start();
        int exit = proc.waitFor();
        if (exit != 0) log.warn("adb exit={} cmd={}", exit, String.join(" ", full));
    }
}
