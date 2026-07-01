package com.sync.api.service;

import com.sync.common.AgentIdProvider;
import com.sync.core.repository.AgentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AgentIdProviderImpl implements AgentIdProvider {

    private final AgentRepository agentRepository;

    @Override
    public long getAgentId(String agentKey) {
        return agentRepository.findByAgentId(agentKey)
            .map(agent -> agent.getId())
            .orElse(0L);
    }
}
