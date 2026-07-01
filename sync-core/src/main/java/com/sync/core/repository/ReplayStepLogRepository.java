package com.sync.core.repository;

import com.sync.core.entity.ReplayStepLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface ReplayStepLogRepository extends JpaRepository<ReplayStepLog, Long> {
    List<ReplayStepLog> findByRunIdOrderByStepIdx(String runId);
    List<ReplayStepLog> findByRunIdOrderByRoundIdxAscStepIdxAsc(String runId);

    @Transactional
    void deleteByRunId(String runId);

    /** 有人工标注的样本,用于评估准确率。 */
    List<ReplayStepLog> findByDiagLabelIsNotNull();
}
