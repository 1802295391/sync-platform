package com.sync.api.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.common.protocol.ActionMessage;
import com.sync.api.service.DirectDispatchService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Slf4j
@Component
@RequiredArgsConstructor
public class SyncWsHandler extends TextWebSocketHandler {

    private final DirectDispatchService dispatchService;
    private final ObjectMapper objectMapper;

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            ActionMessage action = objectMapper.readValue(message.getPayload(), ActionMessage.class);

            if (action.getSessionId() == null) {
                log.warn("Received action with null sessionId, ignoring");
                return;
            }

            Long sessionId = Long.parseLong(action.getSessionId());
            dispatchService.dispatch(sessionId, action);

        } catch (NumberFormatException e) {
            log.error("Invalid sessionId format in sync message: {}", e.getMessage());
        } catch (Exception e) {
            log.error("Failed to handle sync message", e);
        }
    }
}
