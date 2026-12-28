package com.therapy.coredataservice.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.entity.Patient;
import com.therapy.coredataservice.entity.Therapist;
import com.therapy.coredataservice.repository.AuditLogRepository;
import com.therapy.coredataservice.repository.OutboundEventRepository;
import com.therapy.coredataservice.repository.PatientRepository;
import com.therapy.coredataservice.repository.SessionLiveEntryRepository;
import com.therapy.coredataservice.repository.TherapistRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import com.therapy.coredataservice.security.InternalApiKeyFilter;
import com.therapy.coredataservice.security.JwtService;
import com.therapy.coredataservice.service.Team3AiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:live_ws_integration_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "app.security.team3-inbound-key=ws-test-team3-key",
        "app.cors.allowed-origin-patterns=http://localhost:*,http://127.0.0.1:*",
        "app.websocket.auth-timeout-ms=350"
})
class LiveTranscriptWebSocketIntegrationTest {

    private static final String TEAM3_KEY = "ws-test-team3-key";

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private TherapistRepository therapistRepository;

    @Autowired
    private PatientRepository patientRepository;

    @Autowired
    private TherapySessionRepository therapySessionRepository;

    @Autowired
    private SessionLiveEntryRepository sessionLiveEntryRepository;

    @Autowired
    private OutboundEventRepository outboundEventRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @MockBean
    private Team3AiClient team3AiClient;

    private String ownerToken;
    private String otherTherapistToken;
    private UUID sessionId;

    @BeforeEach
    void setUp() throws Exception {
        outboundEventRepository.deleteAll();
        sessionLiveEntryRepository.deleteAll();
        therapySessionRepository.deleteAll();
        patientRepository.deleteAll();
        auditLogRepository.deleteAll();
        therapistRepository.deleteAll();

        Therapist owner = new Therapist();
        owner.setEmail("owner@clinic.co.il");
        owner.setPasswordHash(passwordEncoder.encode("Password123!"));
        owner.setFullName("ד\"ר יוסי");
        owner = therapistRepository.save(owner);
        ownerToken = jwtService.generateToken(owner);

        Therapist other = new Therapist();
        other.setEmail("other@clinic.co.il");
        other.setPasswordHash(passwordEncoder.encode("Password123!"));
        other.setFullName("מטפל אחר");
        other = therapistRepository.save(other);
        otherTherapistToken = jwtService.generateToken(other);

        Patient patient = new Patient();
        patient.setTherapistId(owner.getId());
        patient.setDisplayAlias("נועם");
        patient.setAge(8);
        patient = patientRepository.save(patient);

        // Create session as owner via Contract 1
        HttpHeaders therapistHeaders = new HttpHeaders();
        therapistHeaders.setBearerAuth(ownerToken);
        therapistHeaders.setContentType(MediaType.APPLICATION_JSON);

        Map<String, Object> createBody = Map.of(
                "patientId", patient.getId(),
                "characterId", "char_astro",
                "sessionGoals", "שיחה רגועה"
        );
        ResponseEntity<String> createResp = restTemplate.exchange(
                baseUrl("/api/v1/sessions"),
                HttpMethod.POST,
                new HttpEntity<>(objectMapper.writeValueAsString(createBody), therapistHeaders),
                String.class
        );
        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        sessionId = UUID.fromString(objectMapper.readTree(createResp.getBody()).get("id").asText());

        // Activate session via Team 3 GET /context
        HttpHeaders team3Headers = new HttpHeaders();
        team3Headers.set(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY);
        ResponseEntity<String> ctxResp = restTemplate.exchange(
                baseUrl("/internal/api/v1/sessions/" + sessionId + "/context"),
                HttpMethod.GET,
                new HttpEntity<>(team3Headers),
                String.class
        );
        assertThat(ctxResp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void streamsInitialSnapshotLiveEntriesAndSessionEndedInRealTime() throws Exception {
        UUID turn1 = UUID.randomUUID();
        // Stage entry #1 BEFORE therapist opens WebSocket (must arrive as initial snapshot)
        putLiveEntry(sessionId, 1, turn1, "CHILD", "ציירתי חללית כחולה.", null, null, null);

        TestWsClient client = connect(sessionId);
        try {
            // Send first-message AUTH
            client.send(objectMapper.writeValueAsString(Map.of(
                    "type", "AUTH",
                    "token", ownerToken
            )));

            JsonNode authOk = client.awaitJson(5);
            assertThat(authOk.get("type").asText()).isEqualTo("AUTH_OK");
            assertThat(authOk.get("sessionId").asText()).isEqualTo(sessionId.toString());

            // Snapshot entry #1 arrives immediately
            JsonNode snapshotMsg = client.awaitJson(5);
            assertThat(snapshotMsg.get("type").asText()).isEqualTo("TRANSCRIPT_ENTRY");
            assertThat(snapshotMsg.get("data").get("sequenceNumber").asInt()).isEqualTo(1);
            assertThat(snapshotMsg.get("data").get("speaker").asText()).isEqualTo("CHILD");
            assertThat(snapshotMsg.get("data").get("content").asText()).isEqualTo("ציירתי חללית כחולה.");

            // Optional PING/PONG heartbeat works after auth
            client.send("{\"type\":\"PING\"}");
            JsonNode pong = client.awaitJson(5);
            assertThat(pong.get("type").asText()).isEqualTo("PONG");

            // Now Team 3 writes entry #2 in real time -> must push immediately over WebSocket
            putLiveEntry(
                    sessionId,
                    2,
                    turn1,
                    "CHARACTER",
                    "וואו! ספר לי על החללית שלך!",
                    "{\"emotion\":\"happy\"}",
                    "talk_happy",
                    "REPLY"
            );

            JsonNode liveMsg = client.awaitJson(5);
            assertThat(liveMsg.get("type").asText()).isEqualTo("TRANSCRIPT_ENTRY");
            assertThat(liveMsg.get("data").get("sequenceNumber").asInt()).isEqualTo(2);
            assertThat(liveMsg.get("data").get("speaker").asText()).isEqualTo("CHARACTER");
            assertThat(liveMsg.get("data").get("content").asText()).isEqualTo("וואו! ספר לי על החללית שלך!");
            assertThat(liveMsg.get("data").get("ttsDirectives").asText()).isEqualTo("{\"emotion\":\"happy\"}");
            assertThat(liveMsg.get("data").get("animationTriggerId").asText()).isEqualTo("talk_happy");

            // Therapist ends the session -> must push SESSION_ENDED immediately
            HttpHeaders therapistHeaders = new HttpHeaders();
            therapistHeaders.setBearerAuth(ownerToken);
            ResponseEntity<String> endResp = restTemplate.exchange(
                    baseUrl("/api/v1/sessions/" + sessionId + "/end"),
                    HttpMethod.POST,
                    new HttpEntity<>(therapistHeaders),
                    String.class
            );
            assertThat(endResp.getStatusCode()).isEqualTo(HttpStatus.OK);

            JsonNode endedMsg = client.awaitJson(5);
            assertThat(endedMsg.get("type").asText()).isEqualTo("SESSION_ENDED");
            assertThat(endedMsg.get("sessionId").asText()).isEqualTo(sessionId.toString());
        } finally {
            client.closeQuietly();
        }
    }

    @Test
    void rejectsDifferentTherapistToEnforceTenantIsolation() throws Exception {
        TestWsClient client = connect(sessionId);
        try {
            client.send(objectMapper.writeValueAsString(Map.of(
                    "type", "AUTH",
                    "token", otherTherapistToken
            )));

            JsonNode error = client.awaitJson(5);
            assertThat(error.get("type").asText()).isEqualTo("ERROR");
            CloseStatus closeStatus = client.awaitClose(5);
            assertThat(closeStatus).isNotNull();
            assertThat(closeStatus.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
        } finally {
            client.closeQuietly();
        }
    }

    @Test
    void rejectsInvalidJwtToken() throws Exception {
        TestWsClient client = connect(sessionId);
        try {
            client.send("{\"type\":\"AUTH\",\"token\":\"not-a-valid-jwt\"}");

            JsonNode error = client.awaitJson(5);
            assertThat(error.get("type").asText()).isEqualTo("ERROR");
            CloseStatus closeStatus = client.awaitClose(5);
            assertThat(closeStatus).isNotNull();
            assertThat(closeStatus.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
        } finally {
            client.closeQuietly();
        }
    }

    @Test
    void closesConnectionWhenAuthMessageNotSentBeforeTimeout() throws Exception {
        TestWsClient client = connect(sessionId);
        try {
            JsonNode error = client.awaitJson(5);
            assertThat(error.get("type").asText()).isEqualTo("ERROR");
            assertThat(error.get("message").asText()).containsIgnoringCase("timeout");
            CloseStatus closeStatus = client.awaitClose(5);
            assertThat(closeStatus).isNotNull();
            assertThat(closeStatus.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
        } finally {
            client.closeQuietly();
        }
    }

    private void putLiveEntry(
            UUID targetSessionId,
            int sequenceNumber,
            UUID turnId,
            String speaker,
            String content,
            String ttsDirectives,
            String animationTriggerId,
            String outcome
    ) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.set(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY);
        headers.setContentType(MediaType.APPLICATION_JSON);

        var body = new java.util.LinkedHashMap<String, Object>();
        body.put("turnId", turnId.toString());
        body.put("timestamp", Instant.now().toString());
        body.put("speaker", speaker);
        body.put("content", content);
        body.put("ttsDirectives", ttsDirectives);
        body.put("animationTriggerId", animationTriggerId);
        body.put("outcome", outcome);

        ResponseEntity<String> response = restTemplate.exchange(
                baseUrl("/internal/api/v1/sessions/" + targetSessionId + "/entries/" + sequenceNumber),
                HttpMethod.PUT,
                new HttpEntity<>(objectMapper.writeValueAsString(body), headers),
                String.class
        );
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private TestWsClient connect(UUID targetSessionId) throws Exception {
        StandardWebSocketClient wsClient = new StandardWebSocketClient();
        TestWsClient handler = new TestWsClient(objectMapper);
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("http://localhost:5173");
        URI uri = URI.create("ws://localhost:" + port + "/ws/sessions/" + targetSessionId);
        WebSocketSession session = wsClient.execute(handler, headers, uri).get(5, TimeUnit.SECONDS);
        handler.attach(session);
        return handler;
    }

    private String baseUrl(String path) {
        return "http://localhost:" + port + path;
    }

    private static final class TestWsClient extends TextWebSocketHandler {
        private final ObjectMapper objectMapper;
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CountDownLatch closedLatch = new CountDownLatch(1);
        private final AtomicReference<CloseStatus> closeStatus = new AtomicReference<>();
        private volatile WebSocketSession session;

        private TestWsClient(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        private void attach(WebSocketSession session) {
            this.session = session;
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            messages.offer(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closeStatus.set(status);
            closedLatch.countDown();
        }

        private void send(String payload) throws Exception {
            session.sendMessage(new TextMessage(payload));
        }

        private JsonNode awaitJson(long timeoutSeconds) throws Exception {
            String raw = messages.poll(timeoutSeconds, TimeUnit.SECONDS);
            assertThat(raw).as("Expected WebSocket JSON message within %ds", timeoutSeconds).isNotNull();
            return objectMapper.readTree(raw);
        }

        private CloseStatus awaitClose(long timeoutSeconds) throws Exception {
            assertThat(closedLatch.await(timeoutSeconds, TimeUnit.SECONDS))
                    .as("Expected WebSocket close within %ds", timeoutSeconds)
                    .isTrue();
            return closeStatus.get();
        }

        private void closeQuietly() {
            try {
                if (session != null && session.isOpen()) {
                    session.close();
                }
            } catch (Exception ignored) {
            }
        }
    }
}
