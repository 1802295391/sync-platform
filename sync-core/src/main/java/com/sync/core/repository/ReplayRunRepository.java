package com.sync.core.repository;

import com.sync.core.entity.ReplayRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface ReplayRunRepository extends JpaRepository<ReplayRun, Long> {
    Optional<ReplayRun> findByRunId(String runId);
    List<ReplayRun> findAllByOrderByStartedAtDesc();
    List<ReplayRun> findBySuiteRunId(String suiteRunId);
    List<ReplayRun> findBySuiteRunIdAndTargetUdidOrderByStartedAtAsc(String suiteRunId, String targetUdid);

    @Transactional
    void deleteByRunId(String runId);
}
