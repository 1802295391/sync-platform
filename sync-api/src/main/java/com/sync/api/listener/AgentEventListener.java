package com.sync.api.listener;

import com.sync.core.service.DeviceService;
import com.sync.gateway.AgentDeviceDetailEvent;
import com.sync.gateway.AgentDisconnectedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class AgentEventListener {

    private final DeviceService deviceService;

    @Async
    @EventListener
    public void onDeviceDetail(AgentDeviceDetailEvent event) {
        deviceService.syncDevice(event.getAgentKey(), event.getDeviceInfo());
    }

    @Async
    @EventListener
    public void onAgentDisconnected(AgentDisconnectedEvent event) {
        deviceService.markAgentDevicesOffline(event.getAgentId());
        log.info("Marked all devices offline for agent: {}", event.getAgentId());
    }
}
