package com.sync.common;

/**
 * Provides the numeric database ID for an agent given its string key.
 * Implemented in sync-api (which has DB access) and injected into sync-gateway handlers.
 */
public interface AgentIdProvider {
    /**
     * Returns the numeric DB id for the given agentKey, or 0 if not found.
     */
    long getAgentId(String agentKey);
}
