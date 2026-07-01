package com.sync.common.protocol;

public enum AgentMessageType {
    // Agent → Server
    REGISTER, DEVICE_LIST, HEARTBEAT, STREAM_READY,
    // Server → Agent
    EXECUTE, START_STREAM
}
