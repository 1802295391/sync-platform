package com.sync.api.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sync.common.protocol.ActionMessage;
import com.sync.common.protocol.ActionType;
import com.sync.api.service.DirectDispatchService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SyncWsHandlerTest {

    @Mock DirectDispatchService dispatchService;
    @Mock WebSocketSession wsSession;
    @Spy ObjectMapper objectMapper;
    @InjectMocks SyncWsHandler syncWsHandler;

    @Test
    void shouldDispatchActionToSessionSlaves() throws Exception {
        ActionMessage action = new ActionMessage();
        action.setSessionId("100");
        action.setType(ActionType.TAP);
        action.setX(0.5);
        action.setY(0.5);
        action.setTs(System.currentTimeMillis());

        String json = objectMapper.writeValueAsString(action);
        syncWsHandler.handleTextMessage(wsSession, new TextMessage(json));

        verify(dispatchService).dispatch(eq(100L), argThat(a ->
            a.getType() == ActionType.TAP && a.getX() == 0.5
        ));
    }

    @Test
    void shouldIgnoreMessageWithNullSessionId() throws Exception {
        ActionMessage action = new ActionMessage();
        action.setType(ActionType.TAP);
        // sessionId intentionally left null

        String json = objectMapper.writeValueAsString(action);
        syncWsHandler.handleTextMessage(wsSession, new TextMessage(json));

        verifyNoInteractions(dispatchService);
    }
}
