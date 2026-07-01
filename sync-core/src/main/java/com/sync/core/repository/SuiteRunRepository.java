package com.sync.core.repository;

import com.sync.core.entity.SuiteRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;

public interface SuiteRunRepository extends JpaRepository<SuiteRun, Long> {
    Optional<SuiteRun> findBySuiteRunId(String suiteRunId);
    List<SuiteRun> findAllByOrderByStartedAtDesc();

    boolean existsByScheduledTaskIdAndStatus(Long scheduledTaskId, String status);

    @Transactional
    void deleteBySuiteRunId(String suiteRunId);
}
