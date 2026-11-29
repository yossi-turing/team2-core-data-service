package com.therapy.coredataservice.dto.session;

import jakarta.validation.constraints.NotBlank;

/**
 * Contract 1.4 request DTO for POST /api/v1/sessions/{sessionId}/steering.
 */
public record SessionSteeringRequestDto(
        @NotBlank(message = "instruction is required")
        String instruction,

        String desiredTone,

        String suggestedAnimationTriggerId
) {
}
