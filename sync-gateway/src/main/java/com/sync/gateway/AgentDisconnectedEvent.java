package com.sync.gateway;

import org.springframework.context.ApplicationEvent;

public class AgentDisconnectedEvent extends ApplicationEvent {
    private final String agentId;
    public AgentDisconnectedEvent(Object source, String agentId) {
        super(source);
        this.agentId = agentId;
    }
    public String getAgentId() { return agentId; }
}
