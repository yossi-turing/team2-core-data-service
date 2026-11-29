package com.therapy.coredataservice.dto.internal;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.Instant;
import java.util.UUID;

/**
 * Contract 5.3.1 outbound request payload sent from Team 2 to Team 3 AI Engine:
 * POST {AI_SERVICE_BASE_URL}/internal/api/v1/sessions/{sessionId}/steering
 */
public record Team3SteeringRequestDto(
        UUID eventId,
        String instruction,
        String desiredTone,
        String suggestedAnimationTriggerId,
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        Instant issuedAt
) {
}
