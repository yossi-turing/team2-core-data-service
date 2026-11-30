package com.therapy.coredataservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.crypto.CryptoService;
import com.therapy.coredataservice.repository.AuditLogRepository;
import com.therapy.coredataservice.repository.PatientRepository;
import com.therapy.coredataservice.repository.TherapistRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * טסט אינטגרציה מקצה-לקצה (E2E) של צוות 2 לקראת אינטגרציה מול צוותים 1, 3 ו-5.
 * <p>
 * רץ מול הקונטקסט המלא של Spring Boot <b>כולל שרשרת ה-Security האמיתית</b> (JWT + {@code X-Internal-Service-Key})
 * ומסד H2 בזיכרון, ומכסה:
 * <ol>
 *   <li>אימות והפרדת אבטחה בין חוזה 1 (JWT) לחוזה 5 (מפתח פנימי).</li>
 *   <li>בידוד נתונים בין מטפלים (Tenant Isolation).</li>
 *   <li>זרימת סשן מלאה: הרשמה → מטופל → סשן → context ללא PII → complete → Retry (200) / תוכן שונה (409).</li>
 *   <li>הצפנה במנוחה (AES-256-GCM) – בדיקת SQL ישירה שהשדות הרגישים שמורים מוצפנים.</li>
 * </ol>
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:e2e_flow_integration_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "app.security.internal-service-key=" + EndToEndFlowIntegrationTest.INTERNAL_KEY
})
class EndToEndFlowIntegrationTest {

    static final String INTERNAL_KEY = "e2e-internal-test-key";
    private static final String INTERNAL_HEADER = "X-Internal-Service-Key";
    private static final String PASSWORD = "Password123!";

    // ערכים ייחודיים שקל לזהות אם הם דולפים ל-AI או נשמרים כטקסט גלוי ב-DB
    private static final String PII_PERSONAL_DETAILS = "PII_NOAM_COHEN_ID_123456789_HERZL_10_TLV";
    private static final String PII_THERAPIST_NOTES = "PRIVATE_THERAPIST_NOTE_DO_NOT_LEAK";
    private static final String EMOTIONAL_BACKGROUND = "חרדה חברתית, נטייה להימנעות ממשחקים קבוצתיים";
    private static final String SESSION_GOALS = "לעודד את נועם לשתף חוויה אחת מההפסקה";
    private static final String SENSITIVE_BOUNDARIES = "להימנע משאלות על מעבר הדירה האחרון";
    private static final String CHILD_LINE = "בניתי חללית חדשה מלגו.";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CryptoService cryptoService;

    @Autowired
    private TherapySessionRepository therapySessionRepository;

    @Autowired
    private PatientRepository patientRepository;

    @Autowired
    private TherapistRepository therapistRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @BeforeEach
    void cleanDatabase() {
        // קטלוג הדמויות (char_astro וכו') נטען ע"י CharacterDataSeeder ונשאר בכוונה
        therapySessionRepository.deleteAll();
        patientRepository.deleteAll();
        auditLogRepository.deleteAll();
        therapistRepository.deleteAll();
    }

    // =====================================================================================
    // 1. אימות והפרדת אבטחה
    // =====================================================================================
    @Nested
    @DisplayName("1. Authentication & security separation (Contract 1 JWT vs Contract 5 internal key)")
    class SecuritySeparation {

        @Test
        void registerAndLoginReturnJwtThatGrantsAccessToTherapistApi() throws Exception {
            String token = registerTherapist("security@clinic.co.il");

            MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"security@clinic.co.il\",\"password\":\"%s\"}".formatted(PASSWORD)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tokenType").value("Bearer"))
                    .andExpect(jsonPath("$.accessToken").isNotEmpty())
                    .andReturn();
            assertThat(read(login).get("accessToken").asText()).isNotBlank();

            mockMvc.perform(get("/api/v1/patients").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isOk());
        }

        @Test
        void therapistApiWithoutTokenReturns401() throws Exception {
            mockMvc.perform(get("/api/v1/patients"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401))
                    .andExpect(jsonPath("$.path").value("/api/v1/patients"));

            mockMvc.perform(get("/api/v1/characters"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void therapistApiWithInvalidTokenReturns401() throws Exception {
            mockMvc.perform(get("/api/v1/patients").header(HttpHeaders.AUTHORIZATION, "Bearer not.a.valid.jwt"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void internalApiWithoutServiceKeyReturns401() throws Exception {
            UUID anySessionId = UUID.randomUUID();

            mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", anySessionId))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.status").value(401));

            mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", anySessionId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(completePayload(CHILD_LINE)))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void internalApiWithWrongServiceKeyReturns401() throws Exception {
            mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", UUID.randomUUID())
                            .header(INTERNAL_HEADER, "wrong-key"))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void therapistJwtCannotBeUsedToAccessInternalApi() throws Exception {
            String token = registerTherapist("jwt-to-internal@clinic.co.il");

            mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", UUID.randomUUID())
                            .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isUnauthorized());
        }

        @Test
        void internalServiceKeyCannotBeUsedToAccessTherapistApi() throws Exception {
            mockMvc.perform(get("/api/v1/patients").header(INTERNAL_HEADER, INTERNAL_KEY))
                    .andExpect(status().isUnauthorized());
        }
    }

    // =====================================================================================
    // 2. בידוד נתונים בין מטפלים
    // =====================================================================================
    @Nested
    @DisplayName("2. Tenant isolation between therapists")
    class TenantIsolation {

        @Test
        void therapistBCannotAccessPatientsOrSessionsOfTherapistA() throws Exception {
            String tokenA = registerTherapist("therapist.a@clinic.co.il");
            String tokenB = registerTherapist("therapist.b@clinic.co.il");

            String patientId = createPatient(tokenA);
            String sessionId = createSession(tokenA, patientId);

            // קריאה / עדכון של כרטיס המטופל של מטפל א'
            expectForbiddenOrNotFound(mockMvc.perform(get("/api/v1/patients/{id}", patientId)
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenB))).andReturn());
            expectForbiddenOrNotFound(mockMvc.perform(put("/api/v1/patients/{id}", patientId)
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenB))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(patientPayload())).andReturn());

            // היסטוריית מפגשים, פרטי סשן ועדכון הערות
            expectForbiddenOrNotFound(mockMvc.perform(get("/api/v1/patients/{id}/sessions", patientId)
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenB))).andReturn());
            expectForbiddenOrNotFound(mockMvc.perform(get("/api/v1/sessions/{id}", sessionId)
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenB))).andReturn());
            expectForbiddenOrNotFound(mockMvc.perform(patch("/api/v1/sessions/{id}/notes", sessionId)
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenB))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"therapistSessionNotes\":\"ניסיון חדירה\"}")).andReturn());

            // פתיחת סשן על מטופל שאינו שלו
            expectForbiddenOrNotFound(mockMvc.perform(post("/api/v1/sessions")
                    .header(HttpHeaders.AUTHORIZATION, bearer(tokenB))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(sessionPayload(patientId))).andReturn());

            // רשימת המטופלים של מטפל ב' לא כוללת את המטופל של מטפל א'
            MvcResult listB = mockMvc.perform(get("/api/v1/patients").header(HttpHeaders.AUTHORIZATION, bearer(tokenB)))
                    .andExpect(status().isOk())
                    .andReturn();
            assertThat(read(listB).size()).isZero();
            assertThat(body(listB)).doesNotContain(patientId);

            // מטפל א' עדיין רואה את המטופל שלו
            mockMvc.perform(get("/api/v1/patients/{id}", patientId).header(HttpHeaders.AUTHORIZATION, bearer(tokenA)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(patientId));
        }
    }

    // =====================================================================================
    // 3. זרימת סשן מלאה + איסור דליפת PII + Idempotency
    // =====================================================================================
    @Nested
    @DisplayName("3. Full session flow: create → AI context without PII → complete → retry 200 / conflict 409")
    class FullSessionFlow {

        @Test
        void fullFlowFromRegistrationToArchivedTranscriptWithIdempotentRetry() throws Exception {
            String token = registerTherapist("flow@clinic.co.il");

            // קטלוג דמויות (חוזה 1.3) – כולל avatarUrl ובנק אנימציות
            mockMvc.perform(get("/api/v1/characters").header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.id == 'char_astro')]").isNotEmpty())
                    .andExpect(jsonPath("$[0].avatarUrl").hasJsonPath())
                    .andExpect(jsonPath("$[0].availableAnimations").isArray());

            String patientId = createPatient(token);

            // פתיחת סשן (חוזה 1.4)
            String sessionId = createSession(token, patientId);

            // Contract 5.1 – שליפת Context ע"י צוות 3: CREATED → ACTIVE, ללא PII
            MvcResult contextResult = mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", sessionId)
                            .header(INTERNAL_HEADER, INTERNAL_KEY))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.sessionId").value(sessionId))
                    .andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.character.id").value("char_astro"))
                    .andExpect(jsonPath("$.character.availableAnimations").isNotEmpty())
                    .andExpect(jsonPath("$.patientContext.displayAlias").value("נועם"))
                    .andExpect(jsonPath("$.patientContext.age").value(8))
                    .andExpect(jsonPath("$.patientContext.emotionalBackground").value(EMOTIONAL_BACKGROUND))
                    .andExpect(jsonPath("$.patientContext.personalDetails").doesNotExist())
                    .andExpect(jsonPath("$.patientContext.therapistNotes").doesNotExist())
                    .andExpect(jsonPath("$.sessionDirectives.sessionGoals").value(SESSION_GOALS))
                    .andExpect(jsonPath("$.sessionDirectives.sensitiveBoundaries").value(SENSITIVE_BOUNDARIES))
                    .andReturn();

            String contextJson = body(contextResult);
            assertThat(contextJson)
                    .doesNotContain(PII_PERSONAL_DETAILS)
                    .doesNotContain(PII_THERAPIST_NOTES)
                    .doesNotContain("personalDetails")
                    .doesNotContain("therapistNotes");

            // Contract 5.2 – שמירת הפרוטוקול: ACTIVE → COMPLETED
            String payload = completePayload(CHILD_LINE);
            mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", sessionId)
                            .header(INTERNAL_HEADER, INTERNAL_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.sessionId").value(sessionId))
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.savedTranscriptCount").value(3));

            // Retry עם אותו תוכן בדיוק → 200 OK (ACK) ללא שכפול
            mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", sessionId)
                            .header(INTERNAL_HEADER, INTERNAL_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.savedTranscriptCount").value(3));

            assertThat(countTranscriptRows(sessionId)).isEqualTo(3);

            // תמליל שונה לסשן שכבר נשמר → 409 Conflict בפורמט השגיאה האחיד
            mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", sessionId)
                            .header(INTERNAL_HEADER, INTERNAL_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(completePayload("תוכן שונה לגמרי שלא נשמר")))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.status").value(409))
                    .andExpect(jsonPath("$.error").value("Conflict"))
                    .andExpect(jsonPath("$.path").value("/internal/api/v1/sessions/" + sessionId + "/complete"));

            assertThat(countTranscriptRows(sessionId)).isEqualTo(3);

            // המטפל רואה את הסשן המלא עם התמליל המקורי (חוזה 1.4)
            mockMvc.perform(get("/api/v1/sessions/{id}", sessionId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(sessionId))
                    .andExpect(jsonPath("$.status").value("COMPLETED"))
                    .andExpect(jsonPath("$.durationSeconds").value(1230))
                    .andExpect(jsonPath("$.transcript.length()").value(3))
                    .andExpect(jsonPath("$.transcript[1].speaker").value("CHILD"))
                    .andExpect(jsonPath("$.transcript[1].content").value(CHILD_LINE))
                    .andExpect(jsonPath("$.transcript[2].speaker").value("THERAPIST_STEERING"));

            mockMvc.perform(get("/api/v1/patients/{id}/sessions", patientId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].id").value(sessionId));

            // אחרי סיום – אי אפשר לשלוף Context פעיל
            mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", sessionId)
                            .header(INTERNAL_HEADER, INTERNAL_KEY))
                    .andExpect(status().isBadRequest());
        }

        @Test
        void unknownSessionReturns404OnInternalApi() throws Exception {
            mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", UUID.randomUUID())
                            .header(INTERNAL_HEADER, INTERNAL_KEY))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }
    }

    // =====================================================================================
    // 4. הצפנה במנוחה (AES-256-GCM)
    // =====================================================================================
    @Nested
    @DisplayName("4. Encryption at rest (AES-256-GCM) – raw SQL check")
    class EncryptionAtRest {

        @Test
        void sensitiveFieldsAreStoredEncryptedInDatabaseAndDecryptedThroughApi() throws Exception {
            String token = registerTherapist("crypto@clinic.co.il");
            String patientId = createPatient(token);
            String sessionId = createSession(token, patientId);

            mockMvc.perform(get("/internal/api/v1/sessions/{id}/context", sessionId)
                            .header(INTERNAL_HEADER, INTERNAL_KEY))
                    .andExpect(status().isOk());
            mockMvc.perform(post("/internal/api/v1/sessions/{id}/complete", sessionId)
                            .header(INTERNAL_HEADER, INTERNAL_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(completePayload(CHILD_LINE)))
                    .andExpect(status().isOk());

            // --- טבלת patients ---
            UUID patientUuid = UUID.fromString(patientId);
            assertEncrypted(rawColumn("patients", "display_alias", patientUuid), "נועם");
            assertEncrypted(rawColumn("patients", "personal_details", patientUuid), PII_PERSONAL_DETAILS);
            assertEncrypted(rawColumn("patients", "emotional_background", patientUuid), EMOTIONAL_BACKGROUND);
            assertEncrypted(rawColumn("patients", "therapist_notes", patientUuid), PII_THERAPIST_NOTES);

            // --- טבלת therapy_sessions ---
            UUID sessionUuid = UUID.fromString(sessionId);
            assertEncrypted(rawColumn("therapy_sessions", "session_goals", sessionUuid), SESSION_GOALS);
            assertEncrypted(rawColumn("therapy_sessions", "sensitive_boundaries", sessionUuid), SENSITIVE_BOUNDARIES);

            // --- טבלת session_transcript_entries (תוכן השיחה מילה-במילה) ---
            List<String> rawContents = jdbcTemplate.queryForList(
                    "SELECT content FROM session_transcript_entries WHERE session_id = ? ORDER BY sequence_number",
                    String.class, sessionUuid);
            assertThat(rawContents).hasSize(3);
            assertEncrypted(rawContents.get(1), CHILD_LINE);
            rawContents.forEach(raw -> assertThat(raw).doesNotContain("נועם").doesNotContain("חללית"));

            // --- ה-API מחזיר את הערכים המפוענחים במדויק ---
            mockMvc.perform(get("/api/v1/patients/{id}", patientId).header(HttpHeaders.AUTHORIZATION, bearer(token)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.personalDetails").value(PII_PERSONAL_DETAILS))
                    .andExpect(jsonPath("$.therapistNotes").value(PII_THERAPIST_NOTES));
        }

        private String rawColumn(String table, String column, UUID id) {
            return jdbcTemplate.queryForObject(
                    "SELECT " + column + " FROM " + table + " WHERE id = ?", String.class, id);
        }

        private void assertEncrypted(String rawValue, String plainText) {
            assertThat(rawValue)
                    .as("raw DB value must be ciphertext, not plain text")
                    .isNotNull()
                    .isNotEqualTo(plainText)
                    .doesNotContain(plainText);
            assertThat(cryptoService.decrypt(rawValue))
                    .as("ciphertext must decrypt back to the original value (AES-256-GCM)")
                    .isEqualTo(plainText);
        }
    }

    // =====================================================================================
    // Helpers
    // =====================================================================================

    private String registerTherapist(String email) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\",\"fullName\":\"מטפלת בדיקה\",\"specialty\":\"חרדה חברתית\"}"
                                .formatted(email, PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();
        return read(result).get("accessToken").asText();
    }

    private String createPatient(String token) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/patients")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(patientPayload()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.displayAlias").value("נועם"))
                .andReturn();
        return read(result).get("id").asText();
    }

    private String createSession(String token, String patientId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/sessions")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionPayload(patientId)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.characterId").value("char_astro"))
                .andReturn();
        return read(result).get("id").asText();
    }

    private String patientPayload() throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "displayAlias", "נועם",
                "personalDetails", PII_PERSONAL_DETAILS,
                "age", 8,
                "emotionalBackground", EMOTIONAL_BACKGROUND,
                "interestsAndSafeTopics", "חלל ואסטרונאוטים, לגו, כלבים",
                "longTermGoals", "חיזוק תחושת המסוגלות החברתית",
                "therapistNotes", PII_THERAPIST_NOTES,
                "preferredCharacterIds", List.of("char_astro")));
    }

    private String sessionPayload(String patientId) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "patientId", patientId,
                "characterId", "char_astro",
                "sessionGoals", SESSION_GOALS,
                "focusTopics", "משחקים משותפים בהפסקה",
                "sensitiveBoundaries", SENSITIVE_BOUNDARIES));
    }

    private static String completePayload(String childLine) {
        return """
                {
                  "startedAt": "2026-11-10T16:00:00Z",
                  "endedAt": "2026-11-10T16:20:30Z",
                  "durationSeconds": 1230,
                  "aiSummary": null,
                  "transcript": [
                    {
                      "sequenceNumber": 1,
                      "timestamp": "2026-11-10T16:00:05Z",
                      "speaker": "CHARACTER",
                      "content": "היי נועם! איזה כיף שנפגשנו היום!",
                      "ttsDirectives": "שמח, נלהב",
                      "animationTriggerId": "WAVE_HELLO"
                    },
                    {
                      "sequenceNumber": 2,
                      "timestamp": "2026-11-10T16:00:19Z",
                      "speaker": "CHILD",
                      "content": "%s",
                      "ttsDirectives": null,
                      "animationTriggerId": null
                    },
                    {
                      "sequenceNumber": 3,
                      "timestamp": "2026-11-10T16:00:25Z",
                      "speaker": "THERAPIST_STEERING",
                      "content": "תחמיא לו על החללית ותשאל אם סיפר עליה בהפסקה",
                      "ttsDirectives": null,
                      "animationTriggerId": null
                    }
                  ]
                }
                """.formatted(childLine);
    }

    private Integer countTranscriptRows(String sessionId) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM session_transcript_entries WHERE session_id = ?",
                Integer.class, UUID.fromString(sessionId));
    }

    private static void expectForbiddenOrNotFound(MvcResult result) {
        assertThat(result.getResponse().getStatus())
                .as("cross-tenant access to %s must be blocked", result.getRequest().getRequestURI())
                .isIn(403, 404);
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(body(result));
    }
}
