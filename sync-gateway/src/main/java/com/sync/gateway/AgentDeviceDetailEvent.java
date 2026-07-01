package com.sync.gateway;

import com.sync.common.protocol.AgentMessage;
import org.springframework.context.ApplicationEvent;

public class AgentDeviceDetailEvent extends ApplicationEvent {
    private final String agentKey;
    private final AgentMessage.DeviceInfo deviceInfo;

    public AgentDeviceDetailEvent(Object source, String agentKey, AgentMessage.DeviceInfo deviceInfo) {
        super(source);
        this.agentKey = agentKey;
        this.deviceInfo = deviceInfo;
    }

    public String getAgentKey() { return agentKey; }
    public AgentMessage.DeviceInfo getDeviceInfo() { return deviceInfo; }
}
