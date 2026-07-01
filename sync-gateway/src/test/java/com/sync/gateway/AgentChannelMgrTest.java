// sync-gateway/src/test/java/com/sync/gateway/AgentChannelMgrTest.java
package com.sync.gateway;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class AgentChannelMgrTest {

    @Test
    void shouldRegisterAndRetrieveChannel() {
        AgentChannelMgr mgr = new AgentChannelMgr();
        EmbeddedChannel channel = new EmbeddedChannel();

        mgr.register("agent_01", channel);

        assertThat(mgr.getChannel("agent_01")).isSameAs(channel);
        assertThat(mgr.isOnline("agent_01")).isTrue();
    }

    @Test
    void shouldRemoveChannelOnUnregister() {
        AgentChannelMgr mgr = new AgentChannelMgr();
        EmbeddedChannel channel = new EmbeddedChannel();
        mgr.register("agent_01", channel);

        mgr.unregister("agent_01");

        assertThat(mgr.isOnline("agent_01")).isFalse();
    }
}
