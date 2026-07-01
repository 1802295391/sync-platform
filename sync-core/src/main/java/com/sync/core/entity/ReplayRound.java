package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "replay_rounds")
public class ReplayRound {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false, length = 36)
    private String runId;

    @Column(name = "round_idx", nullable = false)
    private int roundIdx;

    /** running | passed | failed */
    @Column(nullable = false, length = 16)
    private String status = "running";

    @Column(name = "fail_reason", length = 512)
    private String failReason;

    @Column(name = "started_at", nullable = false)
    private LocalDateTime startedAt;

    @Column(name = "finished_at")
    private LocalDateTime finishedAt;
}
