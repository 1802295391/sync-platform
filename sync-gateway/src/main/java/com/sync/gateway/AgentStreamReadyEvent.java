package com.sync.gateway;

import com.sync.common.protocol.AgentMessage;
import org.springframework.context.ApplicationEvent;

public class AgentStreamReadyEvent extends ApplicationEvent {
    private final AgentMessage message;
    public AgentStreamReadyEvent(Object source, AgentMessage message) {
        super(source);
        this.message = message;
    }
    public AgentMessage getMessage() { return message; }
}
