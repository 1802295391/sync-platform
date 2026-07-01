package com.sync.core.repository;

import com.sync.core.entity.ReplayStep;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface ReplayStepRepository extends JpaRepository<ReplayStep, Long> {
    List<ReplayStep> findByScriptIdOrderByStepOrder(Long scriptId);

    @Transactional
    void deleteByScriptId(Long scriptId);
}
