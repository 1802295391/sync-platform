package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "replay_runs")
public class ReplayRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false, length = 36, unique = true)
    private String runId;

    @Column(name = "script_id", nullable = false)
    private Long scriptId;

    @Column(name = "script_name", nullable = false, length = 128)
    private String scriptName;

    @Column(name = "target_udid", nullable = false, length = 64)
    private String targetUdid;

    @Column(name = "suite_run_id", length = 64)
    private String suiteRunId;

    @Column(name = "repeat_count", nullable = false)
    private int repeatCount = 1;

    /** running | done | error | stopped */
    @Column(nullable = false, length = 16)
    private String status = "running";

    @Column(name = "passed_rounds", nullable = false)
    private int passedRounds = 0;

    @Column(name = "failed_rounds", nullable = false)
    private int failedRounds = 0;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
