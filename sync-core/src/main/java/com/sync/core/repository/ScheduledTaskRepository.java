package com.sync.core.repository;

import com.sync.core.entity.ScheduledTask;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface ScheduledTaskRepository extends JpaRepository<ScheduledTask, Long> {
    List<ScheduledTask> findByEnabledTrue();
    List<ScheduledTask> findAllByOrderByIdDesc();
}
