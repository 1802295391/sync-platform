// sync-gateway/src/main/java/com/sync/gateway/AgentWsInitializer.java
package com.sync.gateway;

import io.netty.channel.ChannelInitializer;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.stream.ChunkedWriteHandler;
import lombok.RequiredArgsConstructor;

@RequiredArgsConstructor
public class AgentWsInitializer extends ChannelInitializer<SocketChannel> {

    private final AgentWsHandler agentWsHandler;

    @Override
    protected void initChannel(SocketChannel ch) {
        WebSocketServerProtocolConfig wsConfig = WebSocketServerProtocolConfig.newBuilder()
            .websocketPath("/server/websockets/agent")
            .checkStartsWith(true)
            .build();

        ch.pipeline()
            .addLast(new HttpServerCodec())
            .addLast(new HttpObjectAggregator(65536))
            .addLast(new ChunkedWriteHandler())
            .addLast(new WebSocketServerProtocolHandler(wsConfig))
            .addLast(agentWsHandler);
    }
}
