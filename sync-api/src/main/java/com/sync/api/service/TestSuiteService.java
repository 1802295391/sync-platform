package com.sync.api.service;

import com.sync.core.entity.*;
import com.sync.core.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class TestSuiteService {

    private final TestSuiteRepository        suiteRepo;
    private final TestSuiteScriptRepository  suiteScriptRepo;
    private final SuiteRunRepository         suiteRunRepo;
    private final SuiteDeviceRunRepository   deviceRunRepo;
    private final ReplayRunRepository        runRepo;
    private final ReplayService              replayService;

    /** 自引用代理:经它调用 @Async 方法才会切到 replayExecutor 线程池(绕开 self-invocation 失效)。 */
    @Autowired @Lazy
    private TestSuiteService self;

    private final Set<String> cancelledSuiteRuns = Collections.newSetFromMap(new ConcurrentHashMap<>());
    /** key = suiteRunId|udid → 当前正在跑的子 runId,用于停止时把取消传播给在飞的脚本 */
    private final Map<String, String> currentChildRunId = new ConcurrentHashMap<>();

    // ── 测试集 CRUD ──────────────────────────────────────────────────────────

    public TestSuite createSuite(String name, List<Long> scriptIds) {
        TestSuite suite = new TestSuite();
        suite.setName(name);
        suite = suiteRepo.save(suite);
        saveSuiteScripts(suite.getId(), scriptIds);
        log.info("[Suite] Created id={} name='{}' scripts={}", suite.getId(), name,
                scriptIds == null ? 0 : scriptIds.size());
        return suite;
    }

    public List<TestSuite> listSuites() {
        return suiteRepo.findAll();
    }

    public List<Long> scriptIdsOf(Long suiteId) {
        return suiteScriptRepo.findBySuiteIdOrderBySeqOrder(suiteId).stream()
                .map(TestSuiteScript::getScriptId)
                .toList();
    }

    public TestSuite getSuite(Long id) {
        return suiteRepo.findById(id).orElseThrow();
    }

    public TestSuite updateSuite(Long id, String name, List<Long> scriptIds) {
        TestSuite suite = suiteRepo.findById(id).orElseThrow();
        if (name != null) suite.setName(name);
        suite = suiteRepo.save(suite);
        suiteScriptRepo.deleteBySuiteId(id);
        saveSuiteScripts(id, scriptIds);
        log.info("[Suite] Updated id={} name='{}'", id, suite.getName());
        return suite;
    }

    public void deleteSuite(Long id) {
        suiteScriptRepo.deleteBySuiteId(id);
        suiteRepo.deleteById(id);
        log.info("[Suite] Deleted id={}", id);
    }

    // ── 批量/并行回放 ──────────────────────────────────────────────────────────

    /** 创建批次,为每台设备建 device-run 记录并异步分发。返回 suiteRunId。 */
    public String runSuite(Long suiteId, List<String> targetUdids) {
        TestSuite suite = suiteRepo.findById(suiteId).orElseThrow();
        List<Long> scriptIds = scriptIdsOf(suiteId);
        return startBatch(suite.getName(), suiteId, scriptIds, targetUdids, null);
    }

    /**
     * 统一的批次创建入口:suite 与单脚本共用。
     * @param suiteId         测试集 id;单脚本批次传 null
     * @param scheduledTaskId 来源定时任务 id;手动触发传 null
     */
    public String startBatch(String suiteName, Long suiteId, List<Long> orderedScriptIds,
                             List<String> targetUdids, Long scheduledTaskId) {
        String suiteRunId = UUID.randomUUID().toString();

        SuiteRun sr = new SuiteRun();
        sr.setSuiteRunId(suiteRunId);
        sr.setSuiteId(suiteId);
        sr.setSuiteName(suiteName);
        sr.setScheduledTaskId(scheduledTaskId);
        sr.setStatus("running");
        sr.setTotalDevices(targetUdids.size());
        sr.setStartedAt(LocalDateTime.now());
        suiteRunRepo.save(sr);

        for (String udid : targetUdids) {
            SuiteDeviceRun dr = new SuiteDeviceRun();
            dr.setSuiteRunId(suiteRunId);
            dr.setTargetUdid(udid);
            dr.setStatus("running");
            dr.setStartedAt(LocalDateTime.now());
            deviceRunRepo.save(dr);
        }
        // 经自引用代理分发,确保 @Async 切到 replayExecutor 异步池(每台设备一路并行)
        for (String udid : targetUdids) {
            self.replaySuiteForDevice(suiteRunId, udid, orderedScriptIds);
        }
        log.info("[Suite] Batch started suiteRunId={} suiteId={} scheduledTaskId={} devices={} scripts={}",
                suiteRunId, suiteId, scheduledTaskId, targetUdids.size(), orderedScriptIds.size());
        return suiteRunId;
    }

    /** 全部设备离线时记一条失败批次(0 设备),返回 suiteRunId。 */
    public String recordNoDeviceBatch(String suiteName, Long scheduledTaskId) {
        String suiteRunId = UUID.randomUUID().toString();
        SuiteRun sr = new SuiteRun();
        sr.setSuiteRunId(suiteRunId);
        sr.setSuiteId(null);
        sr.setSuiteName(suiteName);
        sr.setScheduledTaskId(scheduledTaskId);
        sr.setStatus("failed");
        sr.setTotalDevices(0);
        sr.setStartedAt(LocalDateTime.now());
        sr.setFinishedAt(LocalDateTime.now());
        suiteRunRepo.save(sr);
        log.warn("[Suite] No available device, recorded failed batch suiteRunId={} scheduledTaskId={}",
                suiteRunId, scheduledTaskId);
        return suiteRunId;
    }

    /** 一台设备按序跑完测试集所有脚本,遇失败/停止即停(fail-fast)。 */
    @Async("replayExecutor")
    public void replaySuiteForDevice(String suiteRunId, String targetUdid, List<Long> orderedScriptIds) {
        SuiteDeviceRun dr = deviceRunRepo.findBySuiteRunIdAndTargetUdid(suiteRunId, targetUdid)
                .orElseThrow();
        int passed = 0, failed = 0;
        String deviceStatus = "passed";
        String failReason = null;
        String key = suiteRunId + "|" + targetUdid;

        for (Long scriptId : orderedScriptIds) {
            if (cancelledSuiteRuns.contains(suiteRunId)) {
                deviceStatus = "stopped";
                break;
            }
            String childRunId = UUID.randomUUID().toString();
            currentChildRunId.put(key, childRunId);
            String result = replayService.executeScriptRun(scriptId, targetUdid, childRunId, suiteRunId, 1);
            if ("done".equals(result)) {
                passed++;
            } else {
                failed++;
                deviceStatus = "stopped".equals(result) ? "stopped" : "failed";
                failReason = "脚本 #" + scriptId + " 结果=" + result;
                break; // fail-fast
            }
        }
        currentChildRunId.remove(key);

        dr.setPassedScripts(passed);
        dr.setFailedScripts(failed);
        dr.setStatus(deviceStatus);
        dr.setFailReason(failReason);
        dr.setFinishedAt(LocalDateTime.now());
        deviceRunRepo.save(dr);

        maybeFinishSuiteRun(suiteRunId);
    }

    /** 当某批次所有设备路都进入终态时,收敛 suite_runs.status。幂等。 */
    private void maybeFinishSuiteRun(String suiteRunId) {
        List<SuiteDeviceRun> all = deviceRunRepo.findBySuiteRunId(suiteRunId);
        boolean anyRunning = all.stream().anyMatch(d -> "running".equals(d.getStatus()));
        if (anyRunning) return;
        suiteRunRepo.findBySuiteRunId(suiteRunId).ifPresent(sr -> {
            boolean anyStopped = all.stream().anyMatch(d -> "stopped".equals(d.getStatus()));
            boolean anyFailed  = all.stream().anyMatch(d -> "failed".equals(d.getStatus()));
            sr.setStatus(anyStopped ? "stopped" : anyFailed ? "failed" : "done");
            sr.setFinishedAt(LocalDateTime.now());
            suiteRunRepo.save(sr);
        });
    }

    /** 停止整个批次:标记取消集,并把取消传播给每台设备在飞的子 run。 */
    public void stopSuiteRun(String suiteRunId) {
        cancelledSuiteRuns.add(suiteRunId);
        for (SuiteDeviceRun dr : deviceRunRepo.findBySuiteRunId(suiteRunId)) {
            String childRunId = currentChildRunId.get(suiteRunId + "|" + dr.getTargetUdid());
            if (childRunId != null) replayService.cancelRun(childRunId);
        }
        log.info("[Suite] Stop requested suiteRunId={}", suiteRunId);
    }

    public List<SuiteRun> listSuiteRuns() {
        return suiteRunRepo.findAllByOrderByStartedAtDesc();
    }

    public Optional<SuiteRun> findSuiteRun(String suiteRunId) {
        return suiteRunRepo.findBySuiteRunId(suiteRunId);
    }

    public List<SuiteDeviceRun> deviceRunsOf(String suiteRunId) {
        return deviceRunRepo.findBySuiteRunId(suiteRunId);
    }

    /** 某设备路对应的各脚本子 run(供前端下钻报告)。 */
    public List<ReplayRun> scriptRunsOf(String suiteRunId, String targetUdid) {
        return runRepo.findBySuiteRunIdAndTargetUdidOrderByStartedAtAsc(suiteRunId, targetUdid);
    }

    /** 删除批次:级联删每个子 run 的 rounds/logs,再删 device-runs 与 suite-run 自身。 */
    public void deleteSuiteRun(String suiteRunId) {
        cancelledSuiteRuns.remove(suiteRunId);
        for (ReplayRun r : runRepo.findBySuiteRunId(suiteRunId)) {
            replayService.deleteRun(r.getRunId());
        }
        deviceRunRepo.deleteBySuiteRunId(suiteRunId);
        suiteRunRepo.deleteBySuiteRunId(suiteRunId);
        log.info("[Suite] Deleted suiteRunId={}", suiteRunId);
    }

    private void saveSuiteScripts(Long suiteId, List<Long> scriptIds) {
        if (scriptIds == null) return;
        int order = 0;
        for (Long sid : scriptIds) {
            TestSuiteScript link = new TestSuiteScript();
            link.setSuiteId(suiteId);
            link.setScriptId(sid);
            link.setSeqOrder(order++);
            suiteScriptRepo.save(link);
        }
    }
}
