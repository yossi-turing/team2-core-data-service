package com.therapy.coredataservice.entity;

import com.therapy.coredataservice.crypto.CryptoAttributeConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): transactional Outbox row for server-to-server delivery
 * to Team 3 after commit (for {@code /steering} and {@code /end}). The {@code payloadJson} is
 * encrypted at rest with AES-256-GCM. The same {@code eventId} is reused across retries
 * (up to 3 for {@code /end}) so a redelivery is idempotent.
 */
@Entity
@Table(
        name = "outbound_events",
        indexes = {
                @Index(name = "idx_outbound_status", columnList = "status"),
                @Index(name = "idx_outbound_session", columnList = "session_id")
        }
)
public class OutboundEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "session_id", nullable = false)
    private UUID sessionId;

    /** Stable business event id, reused across retries for idempotency. */
    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, length = 16)
    private OutboundEventType type;

    @Column(name = "payload_json", nullable = false, columnDefinition = "TEXT")
    @Convert(converter = CryptoAttributeConverter.class)
    private String payloadJson;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private OutboundStatus status = OutboundStatus.PENDING;

    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        } else {
            createdAt = createdAt.truncatedTo(ChronoUnit.MILLIS);
        }
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public UUID getSessionId() {
        return sessionId;
    }

    public void setSessionId(UUID sessionId) {
        this.sessionId = sessionId;
    }

    public UUID getEventId() {
        return eventId;
    }

    public void setEventId(UUID eventId) {
        this.eventId = eventId;
    }

    public OutboundEventType getType() {
        return type;
    }

    public void setType(OutboundEventType type) {
        this.type = type;
    }

    public String getPayloadJson() {
        return payloadJson;
    }

    public void setPayloadJson(String payloadJson) {
        this.payloadJson = payloadJson;
    }

    public OutboundStatus getStatus() {
        return status;
    }

    public void setStatus(OutboundStatus status) {
        this.status = status;
    }

    public int getAttempts() {
        return attempts;
    }

    public void setAttempts(int attempts) {
        this.attempts = attempts;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public void setLastAttemptAt(Instant lastAttemptAt) {
        this.lastAttemptAt = lastAttemptAt;
    }
}
