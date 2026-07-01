package com.sync.common.protocol;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ActionMessageTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void shouldSerializeAndDeserialize() throws Exception {
        ActionMessage msg = new ActionMessage();
        msg.setSessionId("sess_001");
        msg.setType(ActionType.TAP);
        msg.setX(0.45);
        msg.setY(0.32);
        msg.setTs(System.currentTimeMillis());

        String json = mapper.writeValueAsString(msg);
        ActionMessage restored = mapper.readValue(json, ActionMessage.class);

        assertThat(restored.getSessionId()).isEqualTo("sess_001");
        assertThat(restored.getType()).isEqualTo(ActionType.TAP);
        assertThat(restored.getX()).isEqualTo(0.45);
    }
}
