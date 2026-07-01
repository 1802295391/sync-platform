package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "replay_step_logs")
public class ReplayStepLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false, length = 36)
    private String runId;

    @Column(name = "step_idx", nullable = false)
    private int stepIdx;

    /** Click | Swipe | Wait | Key | Text */
    @Column(name = "action_type", nullable = false, length = 16)
    private String actionType;

    @Column(length = 512)
    private String params;

    @Column(nullable = false, length = 16)
    private String status = "ok";

    @Column(name = "duration_ms", nullable = false)
    private int durationMs;

    @Column(name = "executed_at", nullable = false)
    private LocalDateTime executedAt;

    @Column(name = "round_idx", nullable = false)
    private int roundIdx = 0;

    @Column(name = "debug_log", columnDefinition = "TEXT")
    private String debugLog;

    /** Base64 JPEG screenshot captured at the moment a step finally failed (OCR/assert), or null. */
    @Column(name = "failure_img", columnDefinition = "MEDIUMTEXT")
    private String failureImg;

    // ── AI 失败诊断结果(仅失败步骤可能有,均可空) ──
    @Column(name = "diag_category", length = 32)
    private String diagCategory;

    @Column(name = "diag_bucket", length = 16)
    private String diagBucket;

    @Column(name = "diag_confidence")
    private Double diagConfidence;

    @Column(name = "diag_explanation", columnDefinition = "TEXT")
    private String diagExplanation;

    @Column(name = "diag_suggestion", columnDefinition = "TEXT")
    private String diagSuggestion;

    /** 人工标注的真实根因(评估用),默认 null。 */
    @Column(name = "diag_label", length = 32)
    private String diagLabel;
}
