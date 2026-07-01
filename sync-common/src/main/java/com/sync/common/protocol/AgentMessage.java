package com.sync.common.protocol;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import java.util.List;

@Data
public class AgentMessage {
    private AgentMessageType type;
    private String agentId;
    private String host;
    private int port;
    private String udid;
    private int streamPort;
    private long ts;
    private List<DeviceInfo> devices;
    private ActionMessage action;

    /**
     * Maps Sonic Agent's deviceDetail.device JSON fields.
     *
     * Sonic field names (camelCase):
     *   udId         — device serial / UDID
     *   manufacturer — device manufacturer
     *   model        — device model name
     *   size         — resolution string, e.g. "1080x2400"
     *   version      — OS version string
     *   platform     — 1=Android, 2=iOS
     */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class DeviceInfo {
        /** Sonic field: udId */
        private String udId;
        /** Sonic field: model */
        private String model;
        /** Sonic field: manufacturer */
        private String manufacturer;
        /** Sonic field: version (OS version) */
        private String version;
        /** Sonic field: size, e.g. "1080x2400" */
        private String size;
        /** Sonic field: platform  1=Android, 2=iOS */
        private int platform;
        /** Sonic field: status  e.g. "ONLINE", "OFFLINE", "UNAUTHORIZED", "DISCONNECTED" */
        private String status;
    }
}
