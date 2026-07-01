// sync-gateway/src/main/java/com/sync/gateway/AgentWsHandler.java
package com.sync.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.common.AgentIdProvider;
import com.sync.common.protocol.AgentMessage;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler.HandshakeComplete;
import io.netty.util.AttributeKey;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Handles Sonic Agent WebSocket protocol.
 *
 * Protocol flow:
 *   1. Handshake complete → server sends auth challenge, stores agentKey from URI
 *   2. Agent → {"msg":"agentInfo","host":"...","port":...,"agentKey":"..."}
 *   3. Agent → {"msg":"deviceDetail","device":{...}} (one per device)
 *   4. Agent → {"msg":"ping"} → server replies {"msg":"pong"}
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ChannelHandler.Sharable
public class AgentWsHandler extends SimpleChannelInboundHandler<TextWebSocketFrame> {

    public static final AttributeKey<String> AGENT_KEY_ATTR = AttributeKey.valueOf("agentKey");

    private final AgentChannelMgr channelMgr;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher eventPublisher;

    /** Provided by sync-api at runtime; falls back to 0 if absent. */
    @Autowired(required = false)
    private AgentIdProvider agentIdProvider;

    // -------------------------------------------------------------------------
    // Handshake complete — extract agentKey from URI, send auth challenge
    // URI format: /server/websockets/agent/{agentKey}
    // -------------------------------------------------------------------------
    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof HandshakeComplete handshake) {
            String uri = handshake.requestUri();
            String agentKey = extractAgentKey(uri);
            ctx.channel().attr(AGENT_KEY_ATTR).set(agentKey);
            log.info("WS handshake complete, agentKey={} uri={}", agentKey, uri);
            long numericId = agentIdProvider != null ? agentIdProvider.getAgentId(agentKey) : 0L;
            String authJson = String.format(
                "{\"msg\":\"auth\",\"result\":\"pass\",\"id\":%d,\"highTemp\":45,\"highTempTime\":30,\"remoteTimeout\":1800}",
                numericId);
            sendJson(ctx, authJson);
        } else {
            ctx.fireUserEventTriggered(evt);
        }
    }

    // -------------------------------------------------------------------------
    // Inbound messages
    // -------------------------------------------------------------------------
    @Override
    protected void channelRead0(ChannelHandlerContext ctx, TextWebSocketFrame frame) {
        try {
            JsonNode root = objectMapper.readTree(frame.text());
            String msg = root.path("msg").asText();
            switch (msg) {
                case "agentInfo"    -> handleAgentInfo(ctx, root);
                case "deviceDetail" -> handleDeviceDetail(ctx, root);
                case "ping"         -> handlePing(ctx);
                default             -> log.debug("Unknown Sonic msg: {}", msg);
            }
        } catch (Exception e) {
            log.error("Failed to parse Sonic agent message: {}", e.getMessage());
        }
    }

    private void handleAgentInfo(ChannelHandlerContext ctx, JsonNode root) {
        String agentKey = root.path("agentKey").asText();
        String host     = root.path("host").asText();
        int    port     = root.path("port").asInt();

        // Use agentKey from message (authoritative); fallback to attr set at handshake
        if (!agentKey.isEmpty()) {
            ctx.channel().attr(AGENT_KEY_ATTR).set(agentKey);
        } else {
            agentKey = ctx.channel().attr(AGENT_KEY_ATTR).get();
        }

        channelMgr.register(agentKey, ctx.channel());
        channelMgr.registerMeta(agentKey, host, port);
        log.info("Agent registered: key={} host={} port={}", agentKey, host, port);

        AgentMessage registeredMsg = new AgentMessage();
        registeredMsg.setAgentId(agentKey);
        registeredMsg.setHost(host);
        registeredMsg.setPort(port);
        eventPublisher.publishEvent(new AgentRegisteredEvent(this, registeredMsg));
    }

    private void handleDeviceDetail(ChannelHandlerContext ctx, JsonNode root) {
        String agentKey = ctx.channel().attr(AGENT_KEY_ATTR).get();
        if (agentKey == null) {
            log.warn("Received deviceDetail before agentInfo — ignoring");
            return;
        }
        try {
            // Sonic Agent sends flat fields directly (no nested "device" object)
            log.info("Raw deviceDetail JSON: {}", root);
            AgentMessage.DeviceInfo info = objectMapper.treeToValue(root, AgentMessage.DeviceInfo.class);
            log.info("Device detail from agent {}: udId={} model={} brand={} status={}", agentKey, info.getUdId(), info.getModel(), info.getManufacturer(), info.getStatus());
            eventPublisher.publishEvent(new AgentDeviceDetailEvent(this, agentKey, info));
        } catch (Exception e) {
            log.error("Failed to parse deviceDetail: {}", e.getMessage());
        }
    }

    private void handlePing(ChannelHandlerContext ctx) {
        sendJson(ctx, "{\"msg\":\"pong\"}");
    }

    // -------------------------------------------------------------------------
    // Disconnect
    // -------------------------------------------------------------------------
    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        String agentKey = ctx.channel().attr(AGENT_KEY_ATTR).get();
        if (agentKey != null) {
            channelMgr.unregister(agentKey);
            log.info("Agent disconnected: {}", agentKey);
            eventPublisher.publishEvent(new AgentDisconnectedEvent(this, agentKey));
        }
        ctx.fireChannelInactive();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------
    private void sendJson(ChannelHandlerContext ctx, String json) {
        ctx.writeAndFlush(new TextWebSocketFrame(json));
    }

    /** Extracts last path segment as agentKey. E.g. /server/websockets/agent/abc → abc */
    static String extractAgentKey(String uri) {
        if (uri == null || uri.isEmpty()) return "unknown";
        int q = uri.indexOf('?');
        String path = q >= 0 ? uri.substring(0, q) : uri;
        int last = path.lastIndexOf('/');
        return last >= 0 && last < path.length() - 1 ? path.substring(last + 1) : "unknown";
    }
}
