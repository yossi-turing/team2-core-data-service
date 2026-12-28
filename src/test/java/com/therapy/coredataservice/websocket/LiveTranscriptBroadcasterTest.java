package com.therapy.coredataservice.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.dto.session.TranscriptEntryDto;
import com.therapy.coredataservice.entity.SpeakerType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LiveTranscriptBroadcasterTest {

    private ObjectMapper objectMapper;
    private LiveTranscriptBroadcaster broadcaster;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        broadcaster = new LiveTranscriptBroadcaster(objectMapper);
    }

    @Test
    void sendsAuthOkSnapshotAndDeduplicatesAlreadySentSequences() throws Exception {
        UUID sessionId = UUID.randomUUID();
        List<String> sentPayloads = new ArrayList<>();
        WebSocketSession socket = mockOpenSocket("ws-1", sentPayloads);

        TranscriptEntryDto entry1 = new TranscriptEntryDto(
                1,
                Instant.parse("2026-12-28T10:00:01Z"),
                SpeakerType.CHILD,
                "היי אסטרו!",
                null,
                null
        );
        TranscriptEntryDto entry2 = new TranscriptEntryDto(
                2,
                Instant.parse("2026-12-28T10:00:02Z"),
                SpeakerType.CHARACTER,
                "שלום! איזה כיף לראות אותך!",
                "{\"emotion\":\"warm\"}",
                "wave"
        );

        broadcaster.registerAndSendInitialSnapshot(sessionId, socket, List.of(entry1), false);
        // Re-broadcasting seq 1 must be deduplicated, seq 2 must be delivered.
        broadcaster.broadcastTranscriptEntry(sessionId, entry1);
        broadcaster.broadcastTranscriptEntry(sessionId, entry2);
        // Second SESSION_ENDED must be deduplicated.
        broadcaster.broadcastSessionEnded(sessionId);
        broadcaster.broadcastSessionEnded(sessionId);

        assertThat(sentPayloads).hasSize(4);

        JsonNode authOk = objectMapper.readTree(sentPayloads.get(0));
        assertThat(authOk.get("type").asText()).isEqualTo("AUTH_OK");
        assertThat(authOk.get("sessionId").asText()).isEqualTo(sessionId.toString());

        JsonNode firstMsg = objectMapper.readTree(sentPayloads.get(1));
        assertThat(firstMsg.get("type").asText()).isEqualTo("TRANSCRIPT_ENTRY");
        assertThat(firstMsg.get("data").get("sequenceNumber").asInt()).isEqualTo(1);
        assertThat(firstMsg.get("data").get("content").asText()).isEqualTo("היי אסטרו!");

        JsonNode secondMsg = objectMapper.readTree(sentPayloads.get(2));
        assertThat(secondMsg.get("type").asText()).isEqualTo("TRANSCRIPT_ENTRY");
        assertThat(secondMsg.get("data").get("sequenceNumber").asInt()).isEqualTo(2);
        assertThat(secondMsg.get("data").get("animationTriggerId").asText()).isEqualTo("wave");

        JsonNode endedMsg = objectMapper.readTree(sentPayloads.get(3));
        assertThat(endedMsg.get("type").asText()).isEqualTo("SESSION_ENDED");
        assertThat(endedMsg.get("sessionId").asText()).isEqualTo(sessionId.toString());

        assertThat(broadcaster.getActiveConnectionCount(sessionId)).isEqualTo(1);
        broadcaster.unregister(socket);
        assertThat(broadcaster.getActiveConnectionCount(sessionId)).isZero();
    }

    private static WebSocketSession mockOpenSocket(String id, List<String> sentPayloads) throws Exception {
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.getId()).thenReturn(id);
        when(socket.isOpen()).thenReturn(true);
        doAnswer(inv -> {
            TextMessage msg = inv.getArgument(0);
            sentPayloads.add(msg.getPayload());
            return null;
        }).when(socket).sendMessage(any(TextMessage.class));
        return socket;
    }
}
