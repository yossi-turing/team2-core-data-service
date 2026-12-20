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
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.util.UUID;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): one finalized live transcript entry written via
 * {@code PUT /internal/api/v1/sessions/{id}/entries/{sequenceNumber}} (Staging table).
 * <p>
 * The free-text {@code content} is encrypted at rest with AES-256-GCM. Uniqueness is enforced
 * both on {@code (session_id, sequence_number)} and on {@code (session_id, turn_id, speaker)}.
 */
@Entity
@Table(
        name = "session_live_entries",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_live_entry_session_sequence", columnNames = {"session_id", "sequence_number"}),
                @UniqueConstraint(name = "uk_live_entry_session_turn_speaker", columnNames = {"session_id", "turn_id", "speaker"})
        },
        indexes = {
                @Index(name = "idx_live_entry_session", columnList = "session_id")
        }
)
public class SessionLiveEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "session_id", nullable = false)
    private UUID sessionId;

    @Column(name = "turn_id", nullable = false)
    private UUID turnId;

    @Column(name = "sequence_number", nullable = false)
    private Integer sequenceNumber;

    /** Event time as UTC epoch milliseconds. */
    @Column(name = "timestamp", nullable = false)
    private Long timestampMillis;

    @Enumerated(EnumType.STRING)
    @Column(name = "speaker", nullable = false, length = 32)
    private SpeakerType speaker;

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    @Convert(converter = CryptoAttributeConverter.class)
    private String content;

    /** TTS directives as a JSON string, bounded to 255 characters by the contract. */
    @Column(name = "tts_directives", length = 255)
    private String ttsDirectives;

    @Column(name = "animation_trigger_id", length = 100)
    private String animationTriggerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", length = 16)
    private LiveEntryOutcome outcome;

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

    public UUID getTurnId() {
        return turnId;
    }

    public void setTurnId(UUID turnId) {
        this.turnId = turnId;
    }

    public Integer getSequenceNumber() {
        return sequenceNumber;
    }

    public void setSequenceNumber(Integer sequenceNumber) {
        this.sequenceNumber = sequenceNumber;
    }

    public Long getTimestampMillis() {
        return timestampMillis;
    }

    public void setTimestampMillis(Long timestampMillis) {
        this.timestampMillis = timestampMillis;
    }

    public SpeakerType getSpeaker() {
        return speaker;
    }

    public void setSpeaker(SpeakerType speaker) {
        this.speaker = speaker;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getTtsDirectives() {
        return ttsDirectives;
    }

    public void setTtsDirectives(String ttsDirectives) {
        this.ttsDirectives = ttsDirectives;
    }

    public String getAnimationTriggerId() {
        return animationTriggerId;
    }

    public void setAnimationTriggerId(String animationTriggerId) {
        this.animationTriggerId = animationTriggerId;
    }

    public LiveEntryOutcome getOutcome() {
        return outcome;
    }

    public void setOutcome(LiveEntryOutcome outcome) {
        this.outcome = outcome;
    }
}
