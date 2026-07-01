package com.sync.api.controller;

import com.sync.api.service.DirectDispatchService;
import com.sync.core.entity.SyncSession;
import com.sync.core.service.SessionService;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/sessions")
@RequiredArgsConstructor
public class SessionController {

    private final SessionService        sessionService;
    private final DirectDispatchService dispatchService;

    @GetMapping
    public List<SyncSession> listActive() {
        return sessionService.listActiveSessions();
    }

    @PostMapping
    public SyncSession create(@RequestBody CreateSessionRequest req) {
        return sessionService.createSession(
            req.getName(), req.getMasterDeviceId(), req.getSlaveDeviceIds(), req.getCreatedBy()
        );
    }

    @PostMapping("/{id}/close")
    public ResponseEntity<Void> close(@PathVariable Long id) {
        sessionService.closeSession(id);
        dispatchService.evictSession(id);
        return ResponseEntity.ok().build();
    }

    @PostMapping("/{id}/slaves")
    public ResponseEntity<Void> addSlaves(@PathVariable Long id,
                                           @RequestBody AddSlavesRequest req) {
        sessionService.addSlaves(id, req.getDeviceIds());
        dispatchService.evictSession(id);  // invalidate cache so new slaves are picked up
        return ResponseEntity.ok().build();
    }

    @Data
    public static class AddSlavesRequest {
        private List<Long> deviceIds;
    }

    @Data
    public static class CreateSessionRequest {
        private String name;
        private Long masterDeviceId;
        private List<Long> slaveDeviceIds;
        private String createdBy;
    }
}
