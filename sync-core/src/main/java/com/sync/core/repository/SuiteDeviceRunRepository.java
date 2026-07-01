package com.sync.core.repository;

import com.sync.core.entity.SuiteDeviceRun;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.Optional;

public interface SuiteDeviceRunRepository extends JpaRepository<SuiteDeviceRun, Long> {
    List<SuiteDeviceRun> findBySuiteRunId(String suiteRunId);
    Optional<SuiteDeviceRun> findBySuiteRunIdAndTargetUdid(String suiteRunId, String targetUdid);

    @Transactional
    void deleteBySuiteRunId(String suiteRunId);
}
