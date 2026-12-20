package com.therapy.coredataservice.entity;

import com.therapy.coredataservice.repository.TherapySessionRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #31: the new Contract 5 R2 LIVE-1 fields on TherapySession come up with safe defaults
 * when a session is created the legacy way (nothing set), and findByIdForUpdate resolves the row.
 */
@DataJpaTest(properties = {
        "spring.jpa.hibernate.ddl-auto=create-drop",
        // H2 dialect so PESSIMISTIC_WRITE emits "FOR UPDATE" (H2 rejects Postgres' "FOR NO KEY UPDATE").
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"
})
class TherapySessionR2DefaultsJpaTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TherapySessionRepository repository;

    @Test
    void newSessionGetsSafeLiveDefaults() {
        TherapySession session = new TherapySession();
        session.setPatientId(UUID.randomUUID());
        session.setTherapistId(UUID.randomUUID());
        session.setCharacterId("char_astro");

        TherapySession saved = repository.save(session);
        entityManager.flush();
        entityManager.clear();

        TherapySession loaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getSessionProfile()).isEqualTo(SessionProfile.LIVE_1);
        assertThat(loaded.getArchivePhase()).isEqualTo(ArchivePhase.OPEN);
        assertThat(loaded.getSummaryStatus()).isEqualTo(SummaryStatus.PENDING);
        assertThat(loaded.getLastSteeringRevision()).isZero();
        assertThat(loaded.isSummaryReuseApproved()).isTrue();
        assertThat(loaded.getEndEventId()).isNull();
        assertThat(loaded.getSummaryLastSequence()).isNull();
    }

    @Test
    void findByIdForUpdateResolvesTheRow() {
        TherapySession session = new TherapySession();
        session.setPatientId(UUID.randomUUID());
        session.setTherapistId(UUID.randomUUID());
        session.setCharacterId("char_astro");
        TherapySession saved = repository.save(session);
        entityManager.flush();

        assertThat(repository.findByIdForUpdate(saved.getId())).isPresent();
        assertThat(repository.findByIdForUpdate(UUID.randomUUID())).isEmpty();
    }
}
