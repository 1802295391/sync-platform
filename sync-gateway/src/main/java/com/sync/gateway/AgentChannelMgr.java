// sync-gateway/src/main/java/com/sync/gateway/AgentChannelMgr.java
package com.sync.gateway;

import io.netty.channel.Channel;
import lombok.Data;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AgentChannelMgr {

    private final ConcurrentHashMap<String, Channel>   channels = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AgentMeta> metas    = new ConcurrentHashMap<>();

    // -------------------------------------------------------------------------
    // Channel registration
    // -------------------------------------------------------------------------
    public void register(String agentKey, Channel channel) {
        channels.put(agentKey, channel);
    }

    public void unregister(String agentKey) {
        channels.remove(agentKey);
        metas.remove(agentKey);
    }

    public Channel getChannel(String agentKey) {
        return channels.get(agentKey);
    }

    public boolean isOnline(String agentKey) {
        Channel ch = channels.get(agentKey);
        return ch != null && ch.isActive();
    }

    public Collection<Channel> allChannels() {
        return channels.values();
    }

    // -------------------------------------------------------------------------
    // Meta registration (host / port reported in agentInfo)
    // -------------------------------------------------------------------------
    public void registerMeta(String agentKey, String host, int port) {
        metas.put(agentKey, new AgentMeta(agentKey, host, port));
    }

    public AgentMeta getMeta(String agentKey) {
        return metas.get(agentKey);
    }

    // -------------------------------------------------------------------------
    // Inner value type
    // -------------------------------------------------------------------------
    @Data
    public static class AgentMeta {
        private final String agentKey;
        private final String host;
        private final int    port;
    }
}
