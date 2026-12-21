package com.therapy.coredataservice.entity;

import com.therapy.coredataservice.repository.SessionLiveEntryRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #31: SessionLiveEntry.content is stored encrypted and read back decrypted,
 * and the (session_id, sequence_number) uniqueness is enforced.
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class SessionLiveEntryEncryptionJpaTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private SessionLiveEntryRepository repository;

    private static SessionLiveEntry entry(UUID sessionId, int seq, SpeakerType speaker, String content) {
        SessionLiveEntry e = new SessionLiveEntry();
        e.setSessionId(sessionId);
        e.setTurnId(UUID.randomUUID());
        e.setSequenceNumber(seq);
        e.setTimestampMillis(System.currentTimeMillis());
        e.setSpeaker(speaker);
        e.setContent(content);
        e.setTtsDirectives("{\"rate\":\"slow\"}");
        e.setAnimationTriggerId("talk_warm");
        e.setOutcome(speaker == SpeakerType.CHARACTER ? LiveEntryOutcome.REPLY : null);
        return e;
    }

    @Test
    void contentIsStoredEncryptedAndReadBackDecrypted() {
        UUID sessionId = UUID.randomUUID();
        SessionLiveEntry saved = repository.save(entry(sessionId, 1, SpeakerType.CHILD,
                "אני לא אוהב כשצועקים עליי בכיתה"));
        entityManager.flush();
        entityManager.clear();

        String raw = jdbcTemplate.queryForObject(
                "SELECT content FROM session_live_entries WHERE id = ?", String.class, saved.getId());
        assertThat(raw).isNotNull().doesNotContain("צועקים").doesNotContain("כיתה");

        SessionLiveEntry loaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getContent()).isEqualTo("אני לא אוהב כשצועקים עליי בכיתה");
        assertThat(loaded.getSpeaker()).isEqualTo(SpeakerType.CHILD);
        assertThat(loaded.getOutcome()).isNull();
    }

    @Test
    void duplicateSequenceInSameSessionIsRejected() {
        UUID sessionId = UUID.randomUUID();
        repository.save(entry(sessionId, 1, SpeakerType.CHILD, "ראשון"));
        entityManager.flush();

        assertThatThrownBy(() -> {
            repository.save(entry(sessionId, 1, SpeakerType.CHARACTER, "כפול"));
            entityManager.flush();
        }).isInstanceOf(Exception.class);
    }

    @Test
    void sameSequenceInDifferentSessionsIsAllowedAndQueryable() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        repository.save(entry(a, 1, SpeakerType.CHILD, "א"));
        repository.save(entry(b, 1, SpeakerType.CHILD, "ב"));
        entityManager.flush();
        entityManager.clear();

        assertThat(repository.findBySessionIdOrderBySequenceNumberAsc(a)).hasSize(1);
        assertThat(repository.countBySessionId(b)).isEqualTo(1);
        assertThat(repository.findBySessionIdAndSequenceNumber(a, 1)).isPresent();
    }
}
