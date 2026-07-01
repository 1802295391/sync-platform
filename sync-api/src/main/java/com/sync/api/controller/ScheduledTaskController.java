package com.sync.api.controller;

import com.sync.api.service.CronSupport;
import com.sync.core.entity.ScheduledTask;
import com.sync.core.repository.ReplayScriptRepository;
import com.sync.core.repository.ScheduledTaskRepository;
import com.sync.core.repository.TestSuiteRepository;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/scheduled-tasks")
@RequiredArgsConstructor
public class ScheduledTaskController {

    private final ScheduledTaskRepository taskRepo;
    private final TestSuiteRepository     suiteRepo;
    private final ReplayScriptRepository  scriptRepo;

    @GetMapping
    public List<ScheduledTask> list() {
        return taskRepo.findAllByOrderByIdDesc();
    }

    @PostMapping
    public ResponseEntity<?> create(@RequestBody CreateRequest req) {
        if (req.getName() == null || req.getName().isBlank())
            return ResponseEntity.badRequest().body(Map.of("error", "name required"));
        if (!"suite".equals(req.getTargetType()) && !"script".equals(req.getTargetType()))
            return ResponseEntity.badRequest().body(Map.of("error", "invalid targetType"));
        if (!CronSupport.isValid(req.getCron()))
            return ResponseEntity.badRequest().body(Map.of("error", "invalid cron"));
        if (req.getTargetUdids() == null || req.getTargetUdids().isEmpty())
            return ResponseEntity.badRequest().body(Map.of("error", "targetUdids required"));
        boolean exists = "suite".equals(req.getTargetType())
                ? suiteRepo.existsById(req.getTargetId())
                : scriptRepo.existsById(req.getTargetId());
        if (!exists)
            return ResponseEntity.badRequest().body(Map.of("error", "target not found"));

        ScheduledTask t = new ScheduledTask();
        t.setName(req.getName());
        t.setTargetType(req.getTargetType());
        t.setTargetId(req.getTargetId());
        t.setCron(req.getCron());
        t.setTargetUdids(String.join(",", req.getTargetUdids()));
        t.setEnabled(true);
        t.setNextFireAt(CronSupport.next(req.getCron(), LocalDateTime.now()));
        t.setCreatedAt(LocalDateTime.now());
        return ResponseEntity.ok(taskRepo.save(t));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        taskRepo.deleteById(id);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{id}/enabled")
    public ResponseEntity<?> setEnabled(@PathVariable Long id, @RequestBody EnabledRequest req) {
        return taskRepo.findById(id).map(t -> {
            t.setEnabled(req.isEnabled());
            t.setNextFireAt(req.isEnabled()
                    ? CronSupport.next(t.getCron(), LocalDateTime.now())
                    : null);
            return ResponseEntity.ok(taskRepo.save(t));
        }).orElse(ResponseEntity.notFound().build());
    }

    @Data
    public static class CreateRequest {
        private String       name;
        private String       targetType;
        private Long         targetId;
        private String       cron;
        private List<String> targetUdids;
    }

    @Data
    public static class EnabledRequest {
        private boolean enabled;
    }
}
