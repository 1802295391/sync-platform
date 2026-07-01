package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "devices")
public class Device {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false)
    private String udid;

    private String model;
    private String brand;

    @Column(name = "android_version")
    private String androidVersion;

    @Column(name = "resolution_w")
    private int resolutionW;

    @Column(name = "resolution_h")
    private int resolutionH;

    @Column(name = "agent_id", nullable = false)
    private String agentId;

    /** 1 = Android, 2 = iOS (mirrors Sonic Agent platform field) */
    private int platform;

    private String status;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @Column(name = "last_seen")
    private LocalDateTime lastSeen;

    @PrePersist
    void onCreate() {
        createdAt = updatedAt = LocalDateTime.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = LocalDateTime.now();
    }
}
