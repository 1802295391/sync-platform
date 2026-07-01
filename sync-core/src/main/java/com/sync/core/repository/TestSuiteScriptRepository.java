package com.sync.core.repository;

import com.sync.core.entity.TestSuiteScript;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

public interface TestSuiteScriptRepository extends JpaRepository<TestSuiteScript, Long> {
    List<TestSuiteScript> findBySuiteIdOrderBySeqOrder(Long suiteId);

    @Transactional
    void deleteBySuiteId(Long suiteId);
}
