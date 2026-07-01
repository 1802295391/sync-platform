package com.sync.api.config;

import com.sync.api.ws.ScrcpyStreamHandler;
import com.sync.api.ws.SyncWsHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final SyncWsHandler syncWsHandler;
    private final ScrcpyStreamHandler scrcpyStreamHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(syncWsHandler, "/ws/sync")
                .setAllowedOriginPatterns("*");
        registry.addHandler(scrcpyStreamHandler, "/ws/scrcpy/*")
                .setAllowedOriginPatterns("*");
    }
}
