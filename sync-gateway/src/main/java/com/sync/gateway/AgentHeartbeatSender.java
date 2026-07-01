// sync-gateway/src/main/java/com/sync/gateway/AgentHeartbeatSender.java
package com.sync.gateway;

import io.netty.channel.Channel;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodically sends Sonic heartBeat messages to all connected agents.
 * Sonic protocol: server → agent direction (reversed from old protocol).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentHeartbeatSender {

    private static final String HEARTBEAT_MSG = "{\"msg\":\"heartBeat\"}";

    private final AgentChannelMgr channelMgr;

    @Scheduled(fixedDelay = 10_000)
    public void sendHeartbeats() {
        int sent = 0;
        for (Channel ch : channelMgr.allChannels()) {
            if (ch.isActive()) {
                ch.writeAndFlush(new TextWebSocketFrame(HEARTBEAT_MSG));
                sent++;
            }
        }
        if (sent > 0) {
            log.debug("Sent heartBeat to {} agent(s)", sent);
        }
    }
}
