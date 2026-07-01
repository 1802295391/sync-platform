package com.sync.core.service;

import com.sync.core.entity.SessionSlave;
import com.sync.core.entity.SyncSession;
import com.sync.core.repository.DeviceRepository;
import com.sync.core.repository.SessionSlaveRepository;
import com.sync.core.repository.SyncSessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SessionService {

    private final SyncSessionRepository sessionRepository;
    private final SessionSlaveRepository slaveRepository;
    private final DeviceRepository       deviceRepository;
    private final DeviceStateStore       stateStore;

    @Transactional
    public SyncSession createSession(String name, Long masterDeviceId,
                                     List<Long> slaveDeviceIds, String createdBy) {
        SyncSession session = new SyncSession();
        session.setName(name);
        session.setMasterDeviceId(masterDeviceId);
        session.setStatus("active");
        session.setCreatedBy(createdBy);
        session = sessionRepository.save(session);

        for (Long slaveId : slaveDeviceIds) {
            SessionSlave slave = new SessionSlave();
            SessionSlave.SessionSlaveId id = new SessionSlave.SessionSlaveId();
            id.setSessionId(session.getId());
            id.setDeviceId(slaveId);
            slave.setId(id);
            slaveRepository.save(slave);
            stateStore.addSlave(session.getId(), slaveId);
        }

        log.info("Session {} created with master={} slaves={}", session.getId(), masterDeviceId, slaveDeviceIds);
        return session;
    }

    @Transactional
    public void closeSession(Long sessionId) {
        sessionRepository.findById(sessionId).ifPresent(s -> {
            s.setStatus("closed");
            s.setClosedAt(LocalDateTime.now());
            sessionRepository.save(s);
            stateStore.removeSession(sessionId);
            log.info("Session {} closed", sessionId);
        });
    }

    public List<Long> getSlaveDeviceIds(Long sessionId) {
        return slaveRepository.findDeviceIdsBySessionId(sessionId);
    }

    public List<SyncSession> listActiveSessions() {
        return sessionRepository.findByStatus("active");
    }

    public Optional<SyncSession> findById(Long id) {
        return sessionRepository.findById(id);
    }

    @Transactional
    public void addSlaves(Long sessionId, List<Long> deviceIds) {
        List<Long> toAdd = deviceIds.stream()
            .filter(deviceId -> {
                SessionSlave.SessionSlaveId id = new SessionSlave.SessionSlaveId();
                id.setSessionId(sessionId);
                id.setDeviceId(deviceId);
                return !slaveRepository.existsById(id);
            })
            .toList();

        for (Long deviceId : toAdd) {
            SessionSlave slave = new SessionSlave();
            SessionSlave.SessionSlaveId id = new SessionSlave.SessionSlaveId();
            id.setSessionId(sessionId);
            id.setDeviceId(deviceId);
            slave.setId(id);
            slaveRepository.save(slave);
        }

        if (!toAdd.isEmpty()) {
            toAdd.forEach(deviceId -> stateStore.addSlave(sessionId, deviceId));
            log.info("Added slaves {} to session {}", toAdd, sessionId);
        }
    }
}
