package com.therapy.coredataservice.entity;

import com.therapy.coredataservice.repository.TherapySessionRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #5 – מוודא שהשדות הרגישים של TherapySession ו-TranscriptEntry נשמרים מוצפנים ב-DB
 * ומפוענחים חזרה במדויק (לפי AGENT_SYNC_CONTRACT.md סעיף 4.4).
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class SessionEncryptionJpaTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TherapySessionRepository sessionRepository;

    @Test
    void sessionAndTranscriptSensitiveFieldsAreStoredEncryptedAndReadBackDecrypted() {
        TherapySession session = new TherapySession();
        session.setPatientId(UUID.randomUUID());
        session.setTherapistId(UUID.randomUUID());
        session.setCharacterId("char_astro");
        session.setStatus(SessionStatus.ACTIVE);
        session.setSessionGoals("לחזק ויסות רגשי במצבי תסכול");
        session.setFocusTopics("פרידה מההורים בבוקר, חברויות בכיתה");
        session.setSensitiveBoundaries("לא להזכיר את גירושי ההורים");
        session.setTherapistSessionNotes("הילד נפתח כשמדברים על חלל");
        session.setAiSummary("סשן חיובי, שיתוף פעולה גבוה לקראת הסוף");

        TranscriptEntry entry = new TranscriptEntry();
        entry.setSequenceNumber(1);
        entry.setTimestamp(Instant.now());
        entry.setSpeaker(SpeakerType.CHILD);
        entry.setContent("אני לא אוהב כשצועקים עליי בכיתה");
        session.setTranscript(List.of(entry));

        TherapySession saved = sessionRepository.save(session);
        entityManager.flush();
        UUID entryId = saved.getTranscript().get(0).getId();
        entityManager.clear();

        String rawGoals = jdbcTemplate.queryForObject(
                "SELECT session_goals FROM therapy_sessions WHERE id = ?", String.class, saved.getId());
        String rawBoundaries = jdbcTemplate.queryForObject(
                "SELECT sensitive_boundaries FROM therapy_sessions WHERE id = ?", String.class, saved.getId());
        String rawSummary = jdbcTemplate.queryForObject(
                "SELECT ai_summary FROM therapy_sessions WHERE id = ?", String.class, saved.getId());
        String rawContent = jdbcTemplate.queryForObject(
                "SELECT content FROM session_transcript_entries WHERE id = ?", String.class, entryId);

        assertThat(rawGoals).isNotNull().doesNotContain("ויסות");
        assertThat(rawBoundaries).isNotNull().doesNotContain("גירושי");
        assertThat(rawSummary).isNotNull().doesNotContain("שיתוף");
        assertThat(rawContent).isNotNull().doesNotContain("צועקים");

        // non-sensitive field stays in clear text
        String rawCharacter = jdbcTemplate.queryForObject(
                "SELECT character_id FROM therapy_sessions WHERE id = ?", String.class, saved.getId());
        assertThat(rawCharacter).isEqualTo("char_astro");

        TherapySession loaded = sessionRepository.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getSessionGoals()).isEqualTo("לחזק ויסות רגשי במצבי תסכול");
        assertThat(loaded.getFocusTopics()).isEqualTo("פרידה מההורים בבוקר, חברויות בכיתה");
        assertThat(loaded.getSensitiveBoundaries()).isEqualTo("לא להזכיר את גירושי ההורים");
        assertThat(loaded.getTherapistSessionNotes()).isEqualTo("הילד נפתח כשמדברים על חלל");
        assertThat(loaded.getAiSummary()).isEqualTo("סשן חיובי, שיתוף פעולה גבוה לקראת הסוף");
        assertThat(loaded.getTranscript()).hasSize(1);
        assertThat(loaded.getTranscript().get(0).getContent()).isEqualTo("אני לא אוהב כשצועקים עליי בכיתה");
    }
}
