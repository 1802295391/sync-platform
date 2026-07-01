package com.sync.gateway;

import org.springframework.context.ApplicationEvent;

public class AgentHeartbeatEvent extends ApplicationEvent {
    private final String agentId;
    public AgentHeartbeatEvent(Object source, String agentId) {
        super(source);
        this.agentId = agentId;
    }
    public String getAgentId() { return agentId; }
}
