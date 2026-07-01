package com.sync.core.entity;

import jakarta.persistence.*;
import lombok.Data;
import java.io.Serializable;

@Data
@Entity
@Table(name = "session_slaves")
public class SessionSlave {

    @EmbeddedId
    private SessionSlaveId id;

    @Embeddable
    @Data
    public static class SessionSlaveId implements Serializable {
        @Column(name = "session_id")
        private Long sessionId;

        @Column(name = "device_id")
        private Long deviceId;
    }
}
