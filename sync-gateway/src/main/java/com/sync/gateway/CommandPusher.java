// sync-gateway/src/main/java/com/sync/gateway/CommandPusher.java
package com.sync.gateway;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.common.protocol.ActionMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Pushes action commands to Sonic Agent's control WebSocket endpoint.
 *
 * Android WS:  ws://{host}:{port}/websockets/android/{agentKey}/{udId}/sync
 * iOS WS:      ws://{host}:{port}/websockets/ios/{agentKey}/{udId}/sync
 *
 * Coordinates are received as relative (0–1) and converted to absolute pixels
 * by the caller before being passed in as {@code resolutionW}/{@code resolutionH}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CommandPusher {

    private final AgentChannelMgr channelMgr;
    private final ObjectMapper    objectMapper;

    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /**
     * Push an action to the Sonic Agent that owns this device.
     *
     * @param agentKey    the agent's key (from AgentChannelMgr)
     * @param udid        device serial / UDID
     * @param action      action with relative coordinates (0–1)
     * @param resolutionW device screen width in pixels (used for coord translation)
     * @param resolutionH device screen height in pixels
     * @param platform    1=Android, 2=iOS
     * @return true if the WS message was enqueued successfully
     */
    public boolean push(String agentKey, String udid, ActionMessage action,
                        int resolutionW, int resolutionH, int platform) {
        AgentChannelMgr.AgentMeta meta = channelMgr.getMeta(agentKey);
        if (meta == null) {
            log.warn("No meta for agent {}, cannot push command", agentKey);
            return false;
        }

        String sonicJson = buildSonicCommand(action, resolutionW, resolutionH);
        if (sonicJson == null) return false;

        String ws = buildWsUrl(meta, udid, platform);
        log.debug("Pushing to {}: {}", ws, sonicJson);
        sendOneShot(ws, sonicJson);
        return true;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    /** Builds the Sonic control WS URL based on platform. */
    private String buildWsUrl(AgentChannelMgr.AgentMeta meta, String udid, int platform) {
        String proto = platform == 2 ? "ios" : "android";
        return String.format("ws://%s:%d/websockets/%s/%s/%s/sync",
                meta.getHost(), meta.getPort(), proto, meta.getAgentKey(), udid);
    }

    /**
     * Translates relative coords to absolute pixels and serialises a Sonic command.
     * Returns null if the action type is not supported.
     */
    private String buildSonicCommand(ActionMessage action, int w, int h) {
        int px = (int) Math.round(action.getX() * w);
        int py = (int) Math.round(action.getY() * h);

        try {
            return switch (action.getType()) {
                case TAP ->
                    objectMapper.writeValueAsString(Map.of(
                        "type", "debug", "detail", "tap",
                        "point", px + "," + py));

                case LONG_PRESS ->
                    objectMapper.writeValueAsString(Map.of(
                        "type", "debug", "detail", "longPress",
                        "point", px + "," + py,
                        "duration", action.getDuration()));

                case SWIPE -> {
                    int px2 = (int) Math.round(action.getX2() * w);
                    int py2 = (int) Math.round(action.getY2() * h);
                    yield objectMapper.writeValueAsString(Map.of(
                        "type", "debug", "detail", "swipe",
                        "pointA", px + "," + py,
                        "pointB", px2 + "," + py2,
                        "duration", action.getDuration()));
                }

                case KEY_EVENT ->
                    objectMapper.writeValueAsString(Map.of(
                        "type", "debug", "detail", "keyEvent",
                        "keyCode", action.getKeyCode()));

                case INPUT_EVENT ->
                    objectMapper.writeValueAsString(Map.of(
                        "type", "debug", "detail", "input",
                        "text", action.getText()));

                default -> {
                    log.warn("Unsupported action type: {}", action.getType());
                    yield null;
                }
            };
        } catch (Exception e) {
            log.error("Failed to build Sonic command: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Opens a one-shot WebSocket connection, sends {@code json}, then closes.
     * Fire-and-forget — errors are logged but not propagated.
     */
    private void sendOneShot(String url, String json) {
        HTTP_CLIENT.newWebSocketBuilder()
            .buildAsync(URI.create(url), new WebSocket.Listener() {
                @Override
                public void onOpen(WebSocket ws) {
                    ws.sendText(json, true)
                      .thenRun(() -> ws.sendClose(WebSocket.NORMAL_CLOSURE, "done"));
                }

                @Override
                public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                    return CompletableFuture.completedFuture(null);
                }

                @Override
                public void onError(WebSocket ws, Throwable error) {
                    log.error("WS error pushing to {}: {}", url, error.getMessage());
                }
            });
    }
}
