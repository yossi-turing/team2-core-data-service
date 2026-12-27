package com.therapy.coredataservice.dto.internal;

import com.therapy.coredataservice.entity.LiveEntryOutcome;
import com.therapy.coredataservice.entity.SpeakerType;

import java.time.Instant;
import java.util.UUID;

/**
 * Contract 5 R2 · LIVE-1 request DTO for PUT /internal/api/v1/sessions/{sessionId}/entries/{sequenceNumber}.
 */
public record LiveEntryRequestDto(
        UUID turnId,
        Instant timestamp,
        SpeakerType speaker,
        String content,
        String ttsDirectives,
        String animationTriggerId,
        LiveEntryOutcome outcome
) {
}
