package com.sync.core.repository;

import com.sync.core.entity.ReplayRound;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface ReplayRoundRepository extends JpaRepository<ReplayRound, Long> {
    List<ReplayRound> findByRunIdOrderByRoundIdx(String runId);

    @Transactional
    void deleteByRunId(String runId);
}
