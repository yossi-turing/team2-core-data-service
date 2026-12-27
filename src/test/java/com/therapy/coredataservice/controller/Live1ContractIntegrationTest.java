package com.therapy.coredataservice.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.crypto.CryptoService;
import com.therapy.coredataservice.dto.internal.SteeringReceiptDto;
import com.therapy.coredataservice.dto.internal.Team3EndSessionRequestDto;
import com.therapy.coredataservice.dto.internal.Team3SteeringRequestDto;
import com.therapy.coredataservice.entity.ArchivePhase;
import com.therapy.coredataservice.entity.OutboundEvent;
import com.therapy.coredataservice.entity.OutboundEventType;
import com.therapy.coredataservice.entity.OutboundStatus;
import com.therapy.coredataservice.entity.Patient;
import com.therapy.coredataservice.entity.SessionStatus;
import com.therapy.coredataservice.entity.SummaryStatus;
import com.therapy.coredataservice.entity.TherapySession;
import com.therapy.coredataservice.repository.AuditLogRepository;
import com.therapy.coredataservice.repository.OutboundEventRepository;
import com.therapy.coredataservice.repository.PatientRepository;
import com.therapy.coredataservice.repository.SessionLiveEntryRepository;
import com.therapy.coredataservice.repository.TherapistRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import com.therapy.coredataservice.security.InternalApiKeyFilter;
import com.therapy.coredataservice.service.Team3AiClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:live1_contract_integration_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "app.security.team3-inbound-key=live1-team3-key",
        "app.security.team5-inbound-key=live1-team5-key",
        "app.integrations.team3.end-retry-backoff-ms=0"
})
class Live1ContractIntegrationTest {

    private static final String TEAM3_KEY = "live1-team3-key";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CryptoService cryptoService;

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

    private UUID therapistId;
    private String therapistJwt;
    private Patient patient;

    @BeforeEach
    void setUp() throws Exception {
        reset(team3AiClient);
        when(team3AiClient.forwardSteering(any(), anyLong(), any(Team3SteeringRequestDto.class)))
                .thenReturn(new SteeringReceiptDto("QUEUED", UUID.randomUUID(), 1L));

        outboundEventRepository.deleteAll();
        sessionLiveEntryRepository.deleteAll();
        auditLogRepository.deleteAll();
        therapySessionRepository.deleteAll();
        patientRepository.deleteAll();
        therapistRepository.deleteAll();

        MvcResult reg = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"live1@clinic.co.il\",\"password\":\"Password123!\",\"fullName\":\"ד\\\"ר רונית לוי\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode regNode = objectMapper.readTree(reg.getResponse().getContentAsString(StandardCharsets.UTF_8));
        this.therapistId = UUID.fromString(regNode.get("therapist").get("id").asText());
        this.therapistJwt = regNode.get("accessToken").asText();

        Patient p = new Patient();
        p.setTherapistId(therapistId);
        p.setDisplayAlias("נועם");
        p.setAge(8);
        this.patient = patientRepository.save(p);
    }

    @Test
    void fullLive1LifecycleStagingDrainingTruncatedChildArchiveAndEncryptedSummary() throws Exception {
        // 1. Create session via Contract 1
        UUID sessionId = createSessionViaApi();

        // 2. Staging before activation -> 409 NOT_ACTIVE
        UUID turn1 = UUID.randomUUID();
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/1", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(liveEntryJson(turn1, "2026-12-20T10:00:05.123Z", "CHILD", "שלום אסטרו", null, null, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("NOT_ACTIVE"));

        // 3. Activate via GET /context -> verifies 10 lowercase animations (including talk_warm) & millis startedAt
        mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.character.availableAnimations.length()").value(10))
                .andExpect(jsonPath("$.character.availableAnimations[?(@.animationTriggerId == 'talk_warm')]").isNotEmpty());

        TherapySession activeSession = therapySessionRepository.findById(sessionId).orElseThrow();
        assertThat(activeSession.getStartedAt().getNano() % 1_000_000).isZero();

        // 4. Previous summary -> explicit null when no prior session
        mockMvc.perform(get("/internal/api/v1/sessions/{id}/previous-summary", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId.toString()))
                .andExpect(jsonPath("$.previousSessionSummary").value(nullValue()));

        // 5. Stage entry 1 (CHILD), idempotent retry -> 200, conflict -> 409 CONFLICT, gap at 3 -> 409 GAP(expectedSequence=2)
        String entry1Json = liveEntryJson(turn1, "2026-12-20T10:00:05.123Z", "CHILD", "בניתי חללית מלגו", null, null, null);
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/1", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(entry1Json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId.toString()))
                .andExpect(jsonPath("$.sequenceNumber").value(1))
                .andExpect(jsonPath("$.turnId").value(turn1.toString()));

        // Idempotent retry
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/1", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(entry1Json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sequenceNumber").value(1));

        // Conflict on different content at seq 1
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/1", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(liveEntryJson(turn1, "2026-12-20T10:00:05.123Z", "CHILD", "טקסט שונה", null, null, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        // Gap at seq 3 -> 409 GAP with expectedSequence = 2
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/3", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(liveEntryJson(UUID.randomUUID(), "2026-12-20T10:00:15.000Z", "CHILD", "דילוג", null, null, null)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GAP"))
                .andExpect(jsonPath("$.expectedSequence").value(2));

        // Wrong speaker parity (CHILD at even seq 2) -> 400 INVALID
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/2", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(liveEntryJson(turn1, "2026-12-20T10:00:10.000Z", "CHILD", "שגוי", null, null, null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID"));

        // Stage entry 2 (CHARACTER) and entry 3 (truncated final CHILD utterance)
        String entry2Json = liveEntryJson(turn1, "2026-12-20T10:00:10.456Z", "CHARACTER",
                "איזו חללית מדהימה!", "{\"tone\":\"warm\"}", "talk_warm", "REPLY");
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/2", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(entry2Json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sequenceNumber").value(2));

        UUID turn2 = UUID.randomUUID();
        String entry3Json = liveEntryJson(turn2, "2026-12-20T10:00:20.789Z", "CHILD",
                "היום בהפסקה קצת התביישתי", null, null, null);
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/3", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(entry3Json))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sequenceNumber").value(3));

        // 6. Calling /complete BEFORE /end (archivePhase still OPEN) -> 409 CONFLICT
        String prematureComplete = completeJson(
                activeSession.getStartedAt().toString(),
                activeSession.getStartedAt().plusSeconds(300).toString(),
                300L,
                null
        );
        mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(prematureComplete))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        // 7. Therapist sends steering -> Outbox row persisted as SENT, revision incremented to 1
        mockMvc.perform(post("/api/v1/sessions/{id}/steering", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + therapistJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"instruction\":\"חזק את נועם\",\"desiredTone\":\"calm\",\"suggestedAnimationTriggerId\":\"talk_calm\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FORWARDED"));

        // 8. Therapist ends session -> COMPLETED + DRAINING + Outbox END event SENT
        MvcResult endResult = mockMvc.perform(post("/api/v1/sessions/{id}/end", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + therapistJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andReturn();

        TherapySession drainingSession = therapySessionRepository.findById(sessionId).orElseThrow();
        assertThat(drainingSession.getArchivePhase()).isEqualTo(ArchivePhase.DRAINING);
        assertThat(drainingSession.getEndEventId()).isNotNull();
        assertThat(drainingSession.getLastSteeringRevision()).isEqualTo(1L);

        List<OutboundEvent> outboxEvents = outboundEventRepository.findBySessionIdOrderByCreatedAtAsc(sessionId);
        assertThat(outboxEvents).extracting(OutboundEvent::getType)
                .containsExactly(OutboundEventType.STEERING, OutboundEventType.END);
        assertThat(outboxEvents).extracting(OutboundEvent::getStatus)
                .containsOnly(OutboundStatus.SENT);

        // 9. PUT /summary BEFORE /complete seals archive -> 409 ARCHIVE_PENDING
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/summary", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(summaryJson(drainingSession.getEndEventId(), 3, "a".repeat(64), "READY", "סיכום")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ARCHIVE_PENDING"));

        // 10. POST /complete matching staged entries 1..3 (including truncated final CHILD entry 3!) -> 200 OK + Headers
        String validCompletePayload = completeJson(
                drainingSession.getStartedAt().toString(),
                drainingSession.getEndedAt().toString(),
                drainingSession.getDurationSeconds(),
                null
        );

        MvcResult completeResult = mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCompletePayload))
                .andExpect(status().isOk())
                .andExpect(header().exists(InternalSessionController.HEADER_ARCHIVE_SHA256))
                .andExpect(header().string(InternalSessionController.HEADER_ARCHIVE_END_EVENT_ID,
                        drainingSession.getEndEventId().toString()))
                .andExpect(jsonPath("$.savedTranscriptCount").value(3))
                .andReturn();

        String archiveSha256 = completeResult.getResponse().getHeader(InternalSessionController.HEADER_ARCHIVE_SHA256);
        assertThat(archiveSha256).matches("^[0-9a-f]{64}$");

        // Identical replay returns 200 with exact same headers
        mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validCompletePayload))
                .andExpect(status().isOk())
                .andExpect(header().string(InternalSessionController.HEADER_ARCHIVE_SHA256, archiveSha256))
                .andExpect(header().string(InternalSessionController.HEADER_ARCHIVE_END_EVENT_ID,
                        drainingSession.getEndEventId().toString()));

        // Staging after SEALED -> 410 CLOSED
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/entries/4", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(liveEntryJson(turn2, "2026-12-20T10:00:25.000Z", "CHARACTER", "מאוחר מדי", null, "talk_warm", "REPLY")))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("CLOSED"));

        // 11. PUT /summary with wrong archiveSha256 -> 409 CONFLICT
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/summary", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(summaryJson(drainingSession.getEndEventId(), 3, "f".repeat(64), "READY", "סיכום")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        // PUT /summary exceeding 2000 code points -> 400 INVALID
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/summary", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(summaryJson(drainingSession.getEndEventId(), 3, archiveSha256, "READY", "א".repeat(2001))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID"));

        // PUT /summary READY -> 200 OK, encrypted in DB, transcriptPayloadHash untouched, receipt omits summary text
        String summaryText = "נועם שיתף על חללית הלגו וחש מבוכה קלה בהפסקה.";
        String readySummaryBody = summaryJson(drainingSession.getEndEventId(), 3, archiveSha256, "READY", summaryText);
        MvcResult summaryResult = mockMvc.perform(put("/internal/api/v1/sessions/{id}/summary", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(readySummaryBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(sessionId.toString()))
                .andExpect(jsonPath("$.endEventId").value(drainingSession.getEndEventId().toString()))
                .andExpect(jsonPath("$.lastSequenceNumber").value(3))
                .andExpect(jsonPath("$.status").value("READY"))
                .andReturn();

        assertThat(summaryResult.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain(summaryText);

        // Idempotent retry of PUT /summary -> 200 OK
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/summary", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(readySummaryBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));

        // Conflicting summary on already stored summary -> 409 CONFLICT
        mockMvc.perform(put("/internal/api/v1/sessions/{id}/summary", sessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(summaryJson(drainingSession.getEndEventId(), 3, archiveSha256, "READY", "סיכום אחר")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        // Verify summary is encrypted at rest and transcriptPayloadHash did NOT change
        TherapySession sealed = therapySessionRepository.findById(sessionId).orElseThrow();
        assertThat(sealed.getArchivePhase()).isEqualTo(ArchivePhase.SEALED);
        assertThat(sealed.getSummaryStatus()).isEqualTo(SummaryStatus.READY);
        assertThat(sealed.getTranscriptPayloadHash()).isEqualTo(archiveSha256);
        String rawDbSummary = jdbcTemplate.queryForObject(
                "SELECT ai_summary FROM therapy_sessions WHERE id = ?", String.class, sessionId);
        assertThat(rawDbSummary).isNotEqualTo(summaryText).doesNotContain("חללית");
        assertThat(cryptoService.decrypt(rawDbSummary)).isEqualTo(summaryText);

        // 12. Start a SECOND session for the same patient -> GET /previous-summary returns the first session's READY summary
        UUID secondSessionId = createSessionViaApi();
        mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", secondSessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY))
                .andExpect(status().isOk());

        // Ensure second session startedAt is strictly after first session endedAt
        TherapySession secondSession = therapySessionRepository.findById(secondSessionId).orElseThrow();
        secondSession.setStartedAt(sealed.getEndedAt().plusSeconds(60));
        therapySessionRepository.save(secondSession);

        mockMvc.perform(get("/internal/api/v1/sessions/{id}/previous-summary", secondSessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionId").value(secondSessionId.toString()))
                .andExpect(jsonPath("$.previousSessionSummary").value(summaryText));
    }

    @Test
    void endingCreatedSessionCancelsWithoutCallingTeam3OrCreatingOutbox() throws Exception {
        UUID sessionId = createSessionViaApi();
        reset(team3AiClient);

        mockMvc.perform(post("/api/v1/sessions/{id}/end", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + therapistJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.durationSeconds").value(0));

        TherapySession cancelled = therapySessionRepository.findById(sessionId).orElseThrow();
        assertThat(cancelled.getArchivePhase()).isEqualTo(ArchivePhase.SEALED);
        assertThat(cancelled.getSummaryStatus()).isEqualTo(SummaryStatus.EMPTY);
        assertThat(cancelled.getEndEventId()).isNull();
        assertThat(outboundEventRepository.findBySessionIdOrderByCreatedAtAsc(sessionId)).isEmpty();
        verifyNoInteractions(team3AiClient);
    }

    @Test
    void previousSummaryRespectsApprovalFlagAndEndedAtOrderAndIsolatesPatients() throws Exception {
        UUID currentSessionId = createSessionViaApi();
        TherapySession current = therapySessionRepository.findById(currentSessionId).orElseThrow();
        current.setStatus(SessionStatus.ACTIVE);
        current.setStartedAt(Instant.parse("2026-12-20T12:00:00.000Z"));
        therapySessionRepository.save(current);

        // Older approved READY summary
        saveCompletedSummarySession(patient.getId(), therapistId,
                Instant.parse("2026-12-10T10:00:00.000Z"), SummaryStatus.READY, true, "סיכום ישן");
        // Newer approved READY summary (should win!)
        saveCompletedSummarySession(patient.getId(), therapistId,
                Instant.parse("2026-12-18T10:00:00.000Z"), SummaryStatus.READY, true, "סיכום אחרון מאושר");
        // Even newer READY summary with summaryReuseApproved = false (must be skipped!)
        saveCompletedSummarySession(patient.getId(), therapistId,
                Instant.parse("2026-12-19T10:00:00.000Z"), SummaryStatus.READY, false, "סיכום לא מאושר");
        // Even newer READY summary for ANOTHER patient (must be skipped!)
        Patient otherPatient = new Patient();
        otherPatient.setTherapistId(therapistId);
        otherPatient.setDisplayAlias("אחר");
        otherPatient.setAge(9);
        otherPatient = patientRepository.save(otherPatient);
        saveCompletedSummarySession(otherPatient.getId(), therapistId,
                Instant.parse("2026-12-19T11:00:00.000Z"), SummaryStatus.READY, true, "סיכום של מטופל אחר");

        mockMvc.perform(get("/internal/api/v1/sessions/{id}/previous-summary", currentSessionId)
                        .header(InternalApiKeyFilter.HEADER_NAME, TEAM3_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previousSessionSummary").value("סיכום אחרון מאושר"));
    }

    private UUID createSessionViaApi() throws Exception {
        String payload = """
                {
                  "patientId": "%s",
                  "characterId": "char_astro",
                  "sessionGoals": "מטרה",
                  "focusTopics": "נושא",
                  "sensitiveBoundaries": "גבול"
                }
                """.formatted(patient.getId());
        MvcResult result = mockMvc.perform(post("/api/v1/sessions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + therapistJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("id").asText());
    }

    private void saveCompletedSummarySession(
            UUID patientId, UUID therapistId, Instant endedAt,
            SummaryStatus summaryStatus, boolean reuseApproved, String summaryText
    ) {
        TherapySession s = new TherapySession();
        s.setPatientId(patientId);
        s.setTherapistId(therapistId);
        s.setCharacterId("char_astro");
        s.setStatus(SessionStatus.COMPLETED);
        s.setArchivePhase(ArchivePhase.SEALED);
        s.setTranscriptArchived(true);
        s.setStartedAt(endedAt.minusSeconds(600));
        s.setEndedAt(endedAt);
        s.setDurationSeconds(600L);
        s.setSummaryStatus(summaryStatus);
        s.setSummaryReuseApproved(reuseApproved);
        s.setAiSummary(summaryText);
        therapySessionRepository.save(s);
    }

    private static String liveEntryJson(
            UUID turnId, String timestamp, String speaker, String content,
            String ttsDirectives, String animationTriggerId, String outcome
    ) {
        return """
                {
                  "turnId": "%s",
                  "timestamp": "%s",
                  "speaker": "%s",
                  "content": "%s",
                  "ttsDirectives": %s,
                  "animationTriggerId": %s,
                  "outcome": %s
                }
                """.formatted(
                turnId,
                timestamp,
                speaker,
                content,
                ttsDirectives == null ? "null" : "\"" + ttsDirectives.replace("\"", "\\\"") + "\"",
                animationTriggerId == null ? "null" : "\"" + animationTriggerId + "\"",
                outcome == null ? "null" : "\"" + outcome + "\""
        );
    }

    private static String completeJson(String startedAt, String endedAt, long durationSeconds, String aiSummary) {
        return """
                {
                  "startedAt": "%s",
                  "endedAt": "%s",
                  "durationSeconds": %d,
                  "aiSummary": %s,
                  "transcript": [
                    {
                      "sequenceNumber": 1,
                      "timestamp": "2026-12-20T10:00:05.123Z",
                      "speaker": "CHILD",
                      "content": "בניתי חללית מלגו",
                      "ttsDirectives": null,
                      "animationTriggerId": null
                    },
                    {
                      "sequenceNumber": 2,
                      "timestamp": "2026-12-20T10:00:10.456Z",
                      "speaker": "CHARACTER",
                      "content": "איזו חללית מדהימה!",
                      "ttsDirectives": "{\\"tone\\":\\"warm\\"}",
                      "animationTriggerId": "talk_warm"
                    },
                    {
                      "sequenceNumber": 3,
                      "timestamp": "2026-12-20T10:00:20.789Z",
                      "speaker": "CHILD",
                      "content": "היום בהפסקה קצת התביישתי",
                      "ttsDirectives": null,
                      "animationTriggerId": null
                    }
                  ]
                }
                """.formatted(startedAt, endedAt, durationSeconds, aiSummary == null ? "null" : "\"" + aiSummary + "\"");
    }

    private static String summaryJson(UUID endEventId, int lastSeq, String sha256, String status, String aiSummary) {
        return """
                {
                  "endEventId": "%s",
                  "lastSequenceNumber": %d,
                  "archiveSha256": "%s",
                  "status": "%s",
                  "aiSummary": %s
                }
                """.formatted(endEventId, lastSeq, sha256, status, aiSummary == null ? "null" : "\"" + aiSummary + "\"");
    }
}
