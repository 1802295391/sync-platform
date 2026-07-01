package com.sync.api.service;

import com.sync.core.entity.Device;
import com.sync.core.entity.ReplayScript;
import com.sync.core.entity.ScheduledTask;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ScheduledTaskRepository;
import com.sync.core.repository.SuiteRunRepository;
import com.sync.core.service.DeviceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SchedulerService {

    private final ScheduledTaskRepository taskRepo;
    private final SuiteRunRepository      suiteRunRepo;
    private final DeviceService           deviceService;
    private final TestSuiteService        suiteService;
    private final ReplayScriptRepository  scriptRepo;

    /** 每 30 秒扫一遍启用任务,到点的触发并重算下次时间。 */
    @Scheduled(fixedDelay = 30_000)
    public void tick() {
        LocalDateTime now = LocalDateTime.now();
        for (ScheduledTask t : taskRepo.findByEnabledTrue()) {
            if (t.getNextFireAt() == null || t.getNextFireAt().isAfter(now)) continue;
            try {
                fireOne(t);
            } catch (RuntimeException e) {
                log.error("[Scheduler] fireOne failed taskId={}: {}", t.getId(), e.getMessage(), e);
            }
            try {
                t.setLastFireAt(now);
                t.setNextFireAt(CronSupport.next(t.getCron(), now));
                taskRepo.save(t);
            } catch (RuntimeException e) {
                log.error("[Scheduler] recompute next-fire failed taskId={} cron='{}': {}",
                        t.getId(), t.getCron(), e.getMessage());
            }
        }
    }

    /** 触发一个定时任务一次。public 以便单测与 tick 复用。 */
    public void fireOne(ScheduledTask task) {
        // 1) 跳过:上次批次仍在跑
        if (suiteRunRepo.existsByScheduledTaskIdAndStatus(task.getId(), "running")) {
            log.info("[Scheduler] skip taskId={} '{}' — 上次批次仍在运行", task.getId(), task.getName());
            return;
        }
        // 2) 过滤离线设备
        Set<String> online = deviceService.listOnlineDevices().stream()
                .map(Device::getUdid).collect(Collectors.toSet());
        List<String> udids = Arrays.stream(task.getTargetUdids().split(","))
                .map(String::trim).filter(s -> !s.isEmpty())
                .filter(online::contains).toList();
        // 3) 全离线 → 失败批次
        if (udids.isEmpty()) {
            suiteService.recordNoDeviceBatch(task.getName(), task.getId());
            return;
        }
        // 4) 正常触发
        if ("suite".equals(task.getTargetType())) {
            List<Long> scriptIds = suiteService.scriptIdsOf(task.getTargetId());
            String suiteName = suiteService.getSuite(task.getTargetId()).getName();
            suiteService.startBatch(suiteName, task.getTargetId(), scriptIds, udids, task.getId());
        } else { // script
            Optional<ReplayScript> sc = scriptRepo.findById(task.getTargetId());
            if (sc.isEmpty()) {
                log.warn("[Scheduler] taskId={} 目标脚本 id={} 不存在,跳过", task.getId(), task.getTargetId());
                return;
            }
            suiteService.startBatch(sc.get().getName(), null, List.of(task.getTargetId()), udids, task.getId());
        }
    }
}
