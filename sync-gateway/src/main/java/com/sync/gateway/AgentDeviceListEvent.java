package com.sync.gateway;

import com.sync.common.protocol.AgentMessage;
import org.springframework.context.ApplicationEvent;

public class AgentDeviceListEvent extends ApplicationEvent {
    private final AgentMessage message;
    public AgentDeviceListEvent(Object source, AgentMessage message) {
        super(source);
        this.message = message;
    }
    public AgentMessage getMessage() { return message; }
}
