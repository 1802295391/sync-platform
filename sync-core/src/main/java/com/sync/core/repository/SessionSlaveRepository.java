package com.sync.core.repository;

import com.sync.core.entity.SessionSlave;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import java.util.List;

public interface SessionSlaveRepository extends JpaRepository<SessionSlave, SessionSlave.SessionSlaveId> {
    @Query("SELECT ss.id.deviceId FROM SessionSlave ss WHERE ss.id.sessionId = :sessionId")
    List<Long> findDeviceIdsBySessionId(Long sessionId);
}
