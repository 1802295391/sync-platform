package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "scheduled_task")
public class ScheduledTask {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String name;

    /** suite | script */
    @Column(name = "target_type", nullable = false, length = 16)
    private String targetType;

    @Column(name = "target_id", nullable = false)
    private Long targetId;

    @Column(nullable = false, length = 64)
    private String cron;

    /** 逗号分隔的固定 udid 列表 */
    @Column(name = "target_udids", nullable = false, columnDefinition = "TEXT")
    private String targetUdids;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "next_fire_at")
    private LocalDateTime nextFireAt;

    @Column(name = "last_fire_at")
    private LocalDateTime lastFireAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
