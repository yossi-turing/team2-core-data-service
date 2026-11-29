package com.therapy.coredataservice.dto.session;

import java.time.Instant;
import java.util.UUID;

/**
 * Contract 1.4 response DTO for POST /api/v1/sessions/{sessionId}/steering.
 */
public record SessionSteeringResponseDto(
        UUID sessionId,
        String status,
        Instant forwardedAt
) {
}
