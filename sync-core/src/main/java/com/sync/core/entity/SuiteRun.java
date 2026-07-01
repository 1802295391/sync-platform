package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "suite_runs")
public class SuiteRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "suite_run_id", nullable = false, length = 64, unique = true)
    private String suiteRunId;

    @Column(name = "suite_id")
    private Long suiteId;

    /** 来源定时任务 id;手动触发的批次为 null */
    @Column(name = "scheduled_task_id")
    private Long scheduledTaskId;

    @Column(name = "suite_name", nullable = false, length = 128)
    private String suiteName;

    /** running | done | stopped */
    @Column(nullable = false, length = 16)
    private String status = "running";

    @Column(name = "total_devices", nullable = false)
    private int totalDevices = 0;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
