package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "suite_device_runs")
public class SuiteDeviceRun {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "suite_run_id", nullable = false, length = 64)
    private String suiteRunId;

    @Column(name = "target_udid", nullable = false, length = 64)
    private String targetUdid;

    /** running | passed | failed | stopped */
    @Column(nullable = false, length = 16)
    private String status = "running";

    @Column(name = "passed_scripts", nullable = false)
    private int passedScripts = 0;

    @Column(name = "failed_scripts", nullable = false)
    private int failedScripts = 0;

    @Column(name = "fail_reason", length = 512)
    private String failReason;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
