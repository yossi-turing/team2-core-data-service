package com.therapy.coredataservice.entity;

import com.therapy.coredataservice.repository.OutboundEventRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #31: OutboundEvent.payloadJson is stored encrypted and read back decrypted,
 * with a safe PENDING default status and an auto-populated createdAt.
 */
@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=create-drop")
class OutboundEventEncryptionJpaTest {

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboundEventRepository repository;

    @Test
    void payloadIsStoredEncryptedWithSafeDefaults() {
        UUID sessionId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        String payload = "{\"eventId\":\"" + eventId + "\",\"instruction\":\"הרגע את הילד ועבור לנושא בטוח\"}";

        OutboundEvent event = new OutboundEvent();
        event.setSessionId(sessionId);
        event.setEventId(eventId);
        event.setType(OutboundEventType.STEERING);
        event.setPayloadJson(payload);

        OutboundEvent saved = repository.save(event);
        entityManager.flush();
        entityManager.clear();

        String raw = jdbcTemplate.queryForObject(
                "SELECT payload_json FROM outbound_events WHERE id = ?", String.class, saved.getId());
        assertThat(raw).isNotNull().doesNotContain("instruction").doesNotContain("הרגע");

        OutboundEvent loaded = repository.findById(saved.getId()).orElseThrow();
        assertThat(loaded.getPayloadJson()).isEqualTo(payload);
        assertThat(loaded.getStatus()).isEqualTo(OutboundStatus.PENDING);
        assertThat(loaded.getAttempts()).isZero();
        assertThat(loaded.getCreatedAt()).isNotNull();
        assertThat(loaded.getType()).isEqualTo(OutboundEventType.STEERING);
    }

    @Test
    void findsPendingAndByEventIdForIdempotentRetry() {
        UUID sessionId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        OutboundEvent event = new OutboundEvent();
        event.setSessionId(sessionId);
        event.setEventId(eventId);
        event.setType(OutboundEventType.END);
        event.setPayloadJson("{\"durationSeconds\":123}");
        repository.save(event);
        entityManager.flush();
        entityManager.clear();

        assertThat(repository.findByStatusOrderByCreatedAtAsc(OutboundStatus.PENDING)).hasSize(1);
        assertThat(repository.findBySessionIdAndEventId(sessionId, eventId)).isPresent();
    }
}
