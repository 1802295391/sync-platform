package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

@Data
@Entity
@Table(name = "replay_steps")
public class ReplayStep {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "script_id", nullable = false)
    private Long scriptId;

    @Column(name = "step_order", nullable = false)
    private int stepOrder;

    /** TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | LONG_PRESS | INPUT_EVENT */
    @Column(nullable = false, length = 16)
    private String type;

    @Column(name = "text_target", length = 256)
    private String textTarget;

    /** base64 PNG/JPEG template for SIFT matching */
    @Column(name = "image_tpl", columnDefinition = "MEDIUMTEXT")
    private String imageTpl;

    @Column(name = "hint_x", nullable = false)
    private double hintX;

    @Column(name = "hint_y", nullable = false)
    private double hintY;

    @Column(name = "x2", nullable = false)
    private double x2;

    @Column(name = "y2", nullable = false)
    private double y2;

    @Column(name = "duration_ms", nullable = false)
    private int durationMs = 300;

    @Column(name = "key_code")
    private Integer keyCode;

    @Column(name = "input_text", length = 512)
    private String inputText;

    @Column(name = "assert_texts", columnDefinition = "TEXT")
    private String assertTexts;   // JSON array string, ASSERT step only
}
