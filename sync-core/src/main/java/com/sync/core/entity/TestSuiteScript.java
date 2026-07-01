package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;

@Data
@Entity
@Table(name = "test_suite_scripts")
public class TestSuiteScript {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "suite_id", nullable = false)
    private Long suiteId;

    @Column(name = "script_id", nullable = false)
    private Long scriptId;

    @Column(name = "seq_order", nullable = false)
    private int seqOrder;
}
