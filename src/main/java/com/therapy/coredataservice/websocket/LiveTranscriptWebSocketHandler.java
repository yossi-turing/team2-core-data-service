package com.therapy.coredataservice.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.security.JwtService;
import com.therapy.coredataservice.websocket.LiveTranscriptSnapshotService.SessionSnapshot;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Contract 1.5 plain-JSON WebSocket handler for {@code /ws/sessions/{sessionId}}.
 * <p>
 * Security:
 * <ul>
 *   <li>No JWT in URL query strings. The client must send {@code {"type":"AUTH","token":"<JWT>"}}
 *       as its first message within {@code app.websocket.auth-timeout-ms} (default 5000ms).</li>
 *   <li>Validates JWT ({@code ROLE_THERAPIST}) and therapist ownership of {@code sessionId}.</li>
 *   <li>Never logs tokens, raw message payloads, or clinical content.</li>
 * </ul>
 */
@Component
public class LiveTranscriptWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(LiveTranscriptWebSocketHandler.class);
    private static final String WS_SESSIONS_PREFIX = "/ws/sessions/";
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;
    private final LiveTranscriptSnapshotService snapshotService;
    private final LiveTranscriptBroadcaster broadcaster;
    private final ObjectMapper objectMapper;
    private final long authTimeoutMs;

    private final ScheduledExecutorService timeoutScheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ws-auth-timeout");
        thread.setDaemon(true);
        return thread;
    });

    private final ConcurrentHashMap<String, ConnectionState> connections = new ConcurrentHashMap<>();

    public LiveTranscriptWebSocketHandler(
            JwtService jwtService,
            LiveTranscriptSnapshotService snapshotService,
            LiveTranscriptBroadcaster broadcaster,
            ObjectMapper objectMapper,
            @Value("${app.websocket.auth-timeout-ms:5000}") long authTimeoutMs
    ) {
        this.jwtService = jwtService;
        this.snapshotService = snapshotService;
        this.broadcaster = broadcaster;
        this.objectMapper = objectMapper;
        this.authTimeoutMs = Math.max(100L, authTimeoutMs);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession wsSession) {
        Optional<UUID> sessionIdOpt = extractSessionId(wsSession.getUri());
        if (sessionIdOpt.isEmpty()) {
            sendErrorAndClose(wsSession, "Invalid sessionId in WebSocket path");
            return;
        }

        UUID sessionId = sessionIdOpt.get();
        ConnectionState state = new ConnectionState(sessionId);
        connections.put(wsSession.getId(), state);

        state.timeoutTask = timeoutScheduler.schedule(() -> {
            if (!state.authenticated && wsSession.isOpen()) {
                log.debug("Closing unauthenticated WebSocket connection for session {} after auth timeout.", sessionId);
                sendErrorAndClose(wsSession, "Authentication timeout");
            }
        }, authTimeoutMs, TimeUnit.MILLISECONDS);
    }

    @Override
    protected void handleTextMessage(WebSocketSession wsSession, TextMessage message) {
        ConnectionState state = connections.get(wsSession.getId());
        if (state == null) {
            sendErrorAndClose(wsSession, "Connection state not initialized");
            return;
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(message.getPayload());
        } catch (JsonProcessingException ex) {
            if (!state.authenticated) {
                sendErrorAndClose(wsSession, "Malformed JSON message");
            }
            return;
        }

        if (root == null || !root.isObject()) {
            if (!state.authenticated) {
                sendErrorAndClose(wsSession, "Expected JSON object");
            }
            return;
        }

        String type = root.path("type").asText("");

        if (state.authenticated) {
            if ("PING".equalsIgnoreCase(type)) {
                sendQuietly(wsSession, Map.of("type", "PONG"));
            }
            return;
        }

        if (!"AUTH".equals(type)) {
            sendErrorAndClose(wsSession, "First message must be AUTH");
            return;
        }

        String rawToken = root.path("token").asText("");
        String token = rawToken.startsWith(BEARER_PREFIX)
                ? rawToken.substring(BEARER_PREFIX.length()).trim()
                : rawToken.trim();

        Optional<UUID> therapistIdOpt = jwtService.validateAndExtractTherapistId(token);
        if (therapistIdOpt.isEmpty()) {
            sendErrorAndClose(wsSession, "Invalid or expired therapist JWT");
            return;
        }

        Optional<SessionSnapshot> snapshotOpt = snapshotService.loadOwnedSnapshot(state.sessionId, therapistIdOpt.get());
        if (snapshotOpt.isEmpty()) {
            sendErrorAndClose(wsSession, "Access denied or session not found");
            return;
        }

        state.authenticated = true;
        cancelTimeout(state);

        SessionSnapshot snapshot = snapshotOpt.get();
        broadcaster.registerAndSendInitialSnapshot(
                state.sessionId,
                wsSession,
                snapshot.entries(),
                snapshot.completed()
        );
    }

    @Override
    public void afterConnectionClosed(WebSocketSession wsSession, CloseStatus status) {
        cleanup(wsSession);
    }

    @Override
    public void handleTransportError(WebSocketSession wsSession, Throwable exception) {
        log.debug("WebSocket transport error: {}", exception.getClass().getSimpleName());
        cleanup(wsSession);
    }

    @PreDestroy
    public void shutdown() {
        timeoutScheduler.shutdownNow();
    }

    private void cleanup(WebSocketSession wsSession) {
        if (wsSession == null) {
            return;
        }
        ConnectionState removed = connections.remove(wsSession.getId());
        if (removed != null) {
            cancelTimeout(removed);
        }
        broadcaster.unregister(wsSession);
    }

    private void cancelTimeout(ConnectionState state) {
        ScheduledFuture<?> task = state.timeoutTask;
        if (task != null) {
            task.cancel(false);
        }
    }

    private void sendErrorAndClose(WebSocketSession wsSession, String errorMessage) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "ERROR");
        payload.put("message", errorMessage);
        sendQuietly(wsSession, payload);
        try {
            if (wsSession.isOpen()) {
                wsSession.close(CloseStatus.POLICY_VIOLATION);
            }
        } catch (IOException | IllegalStateException ignored) {
            // Connection already closed.
        } finally {
            cleanup(wsSession);
        }
    }

    private void sendQuietly(WebSocketSession wsSession, Map<String, Object> payload) {
        if (!wsSession.isOpen()) {
            return;
        }
        try {
            wsSession.sendMessage(new TextMessage(objectMapper.writeValueAsString(payload)));
        } catch (IOException | IllegalStateException ignored) {
            // Best-effort error or pong delivery.
        }
    }

    static Optional<UUID> extractSessionId(URI uri) {
        if (uri == null || uri.getPath() == null) {
            return Optional.empty();
        }
        String path = uri.getPath();
        int idx = path.lastIndexOf(WS_SESSIONS_PREFIX);
        if (idx < 0) {
            return Optional.empty();
        }
        String rawId = path.substring(idx + WS_SESSIONS_PREFIX.length());
        if (rawId.endsWith("/")) {
            rawId = rawId.substring(0, rawId.length() - 1);
        }
        if (rawId.isEmpty() || rawId.contains("/")) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(rawId));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }

    private static final class ConnectionState {
        private final UUID sessionId;
        private volatile boolean authenticated = false;
        private volatile ScheduledFuture<?> timeoutTask;

        private ConnectionState(UUID sessionId) {
            this.sessionId = sessionId;
        }
    }
}
