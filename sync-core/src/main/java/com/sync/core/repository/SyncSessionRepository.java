package com.sync.core.repository;

import com.sync.core.entity.SyncSession;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface SyncSessionRepository extends JpaRepository<SyncSession, Long> {
    List<SyncSession> findByStatus(String status);
}
