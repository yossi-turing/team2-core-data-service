package com.therapy.coredataservice.websocket;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.util.List;

/**
 * Registers the plain-JSON Contract 1.5 WebSocket endpoint {@code /ws/sessions/{sessionId}}
 * using the same {@code app.cors.allowed-origin-patterns} configuration as REST endpoints.
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final LiveTranscriptWebSocketHandler liveTranscriptWebSocketHandler;
    private final String[] allowedOriginPatterns;

    public WebSocketConfig(
            LiveTranscriptWebSocketHandler liveTranscriptWebSocketHandler,
            @Value("${app.cors.allowed-origin-patterns:http://localhost:*,http://127.0.0.1:*}")
            List<String> allowedOriginPatterns
    ) {
        this.liveTranscriptWebSocketHandler = liveTranscriptWebSocketHandler;
        this.allowedOriginPatterns = allowedOriginPatterns.stream()
                .map(String::trim)
                .filter(pattern -> !pattern.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(liveTranscriptWebSocketHandler, "/ws/sessions/*")
                .setAllowedOriginPatterns(allowedOriginPatterns);
    }
}
