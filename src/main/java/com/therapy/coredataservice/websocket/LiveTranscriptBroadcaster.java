package com.therapy.coredataservice.websocket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.dto.session.TranscriptEntryDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe registry and broadcaster for authenticated Contract 1.5 WebSocket connections.
 * Never logs conversation content, PII, or JWT tokens.
 */
@Component
public class LiveTranscriptBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(LiveTranscriptBroadcaster.class);
    private static final int SEND_TIME_LIMIT_MS = 5_000;
    private static final int BUFFER_SIZE_LIMIT_BYTES = 512 * 1024;

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<UUID, Set<AuthenticatedSocket>> socketsBySessionId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AuthenticatedSocket> socketsByWsId = new ConcurrentHashMap<>();

    public LiveTranscriptBroadcaster(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Registers an authenticated therapist socket for {@code sessionId} and atomically sends
     * {@code AUTH_OK}, any existing transcript snapshot in sequence order, and {@code SESSION_ENDED}
     * if the session is already completed. Holding the per-socket lock across registration and
     * snapshot replay prevents out-of-order or duplicate delivery of concurrent live entries.
     */
    public void registerAndSendInitialSnapshot(
            UUID sessionId,
            WebSocketSession rawSession,
            List<TranscriptEntryDto> snapshot,
            boolean alreadyCompleted
    ) {
        WebSocketSession safeSession = wrapSession(rawSession);
        AuthenticatedSocket socket = new AuthenticatedSocket(sessionId, safeSession);

        synchronized (socket) {
            socketsByWsId.put(rawSession.getId(), socket);
            socketsBySessionId.computeIfAbsent(sessionId, ignored -> ConcurrentHashMap.newKeySet()).add(socket);

            if (!sendPayload(socket, buildAuthOkPayload(sessionId))) {
                unregisterById(rawSession.getId());
                return;
            }

            if (snapshot != null) {
                for (TranscriptEntryDto entry : snapshot) {
                    if (entry == null || entry.getSequenceNumber() == null) {
                        continue;
                    }
                    if (!sendPayload(socket, buildTranscriptEntryPayload(entry))) {
                        unregisterById(rawSession.getId());
                        return;
                    }
                    socket.lastSentSequence = Math.max(socket.lastSentSequence, entry.getSequenceNumber());
                }
            }

            if (alreadyCompleted) {
                socket.endedSent = true;
                if (!sendPayload(socket, buildSessionEndedPayload(sessionId))) {
                    unregisterById(rawSession.getId());
                }
            }
        }
    }

    public void unregister(WebSocketSession wsSession) {
        if (wsSession != null) {
            unregisterById(wsSession.getId());
        }
    }

    public void broadcastTranscriptEntry(UUID sessionId, TranscriptEntryDto entry) {
        if (sessionId == null || entry == null || entry.getSequenceNumber() == null) {
            return;
        }
        Set<AuthenticatedSocket> sockets = socketsBySessionId.get(sessionId);
        if (sockets == null || sockets.isEmpty()) {
            return;
        }

        String json = serialize(buildTranscriptEntryPayload(entry));
        if (json == null) {
            return;
        }

        int sequenceNumber = entry.getSequenceNumber();
        for (AuthenticatedSocket socket : sockets) {
            synchronized (socket) {
                if (sequenceNumber <= socket.lastSentSequence) {
                    continue;
                }
                if (sendSerialized(socket, json)) {
                    socket.lastSentSequence = sequenceNumber;
                } else {
                    unregisterById(socket.wsId);
                }
            }
        }
    }

    public void broadcastSessionEnded(UUID sessionId) {
        if (sessionId == null) {
            return;
        }
        Set<AuthenticatedSocket> sockets = socketsBySessionId.get(sessionId);
        if (sockets == null || sockets.isEmpty()) {
            return;
        }

        String json = serialize(buildSessionEndedPayload(sessionId));
        if (json == null) {
            return;
        }

        for (AuthenticatedSocket socket : sockets) {
            synchronized (socket) {
                if (socket.endedSent) {
                    continue;
                }
                socket.endedSent = true;
                if (!sendSerialized(socket, json)) {
                    unregisterById(socket.wsId);
                }
            }
        }
    }

    public int getActiveConnectionCount(UUID sessionId) {
        Set<AuthenticatedSocket> sockets = socketsBySessionId.get(sessionId);
        return sockets == null ? 0 : sockets.size();
    }

    private void unregisterById(String wsId) {
        AuthenticatedSocket removed = socketsByWsId.remove(wsId);
        if (removed == null) {
            return;
        }
        socketsBySessionId.computeIfPresent(removed.sessionId, (ignored, set) -> {
            set.remove(removed);
            return set.isEmpty() ? null : set;
        });
    }

    private WebSocketSession wrapSession(WebSocketSession rawSession) {
        if (rawSession instanceof ConcurrentWebSocketSessionDecorator) {
            return rawSession;
        }
        return new ConcurrentWebSocketSessionDecorator(rawSession, SEND_TIME_LIMIT_MS, BUFFER_SIZE_LIMIT_BYTES);
    }

    private boolean sendPayload(AuthenticatedSocket socket, Map<String, Object> payload) {
        String json = serialize(payload);
        return json != null && sendSerialized(socket, json);
    }

    private boolean sendSerialized(AuthenticatedSocket socket, String json) {
        if (!socket.wsSession.isOpen()) {
            return false;
        }
        try {
            socket.wsSession.sendMessage(new TextMessage(json));
            return true;
        } catch (IOException | IllegalStateException ex) {
            log.debug("Failed to push WebSocket message for session {} (socket closed or send error): {}",
                    socket.sessionId, ex.getClass().getSimpleName());
            return false;
        }
    }

    private String serialize(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            log.error("Failed to serialize WebSocket event payload: {}", ex.getClass().getSimpleName());
            return null;
        }
    }

    private static Map<String, Object> buildAuthOkPayload(UUID sessionId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "AUTH_OK");
        map.put("sessionId", sessionId);
        return map;
    }

    private static Map<String, Object> buildTranscriptEntryPayload(TranscriptEntryDto entry) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "TRANSCRIPT_ENTRY");
        map.put("data", entry);
        return map;
    }

    private static Map<String, Object> buildSessionEndedPayload(UUID sessionId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", "SESSION_ENDED");
        map.put("sessionId", sessionId);
        return map;
    }

    private static final class AuthenticatedSocket {
        private final UUID sessionId;
        private final String wsId;
        private final WebSocketSession wsSession;
        private int lastSentSequence = 0;
        private boolean endedSent = false;

        private AuthenticatedSocket(UUID sessionId, WebSocketSession wsSession) {
            this.sessionId = sessionId;
            this.wsId = wsSession.getId();
            this.wsSession = wsSession;
        }
    }
}
