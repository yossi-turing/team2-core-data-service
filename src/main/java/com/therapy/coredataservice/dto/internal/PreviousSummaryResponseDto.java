package com.therapy.coredataservice.dto.internal;

import java.util.UUID;

/**
 * Contract 5 R2 · LIVE-1 response DTO for GET /internal/api/v1/sessions/{sessionId}/previous-summary.
 * Explicitly serializes {@code previousSessionSummary: null} when no prior eligible summary exists,
 * and never exposes PII or prior session provenance IDs.
 */
public record PreviousSummaryResponseDto(
        UUID sessionId,
        String previousSessionSummary
) {
}
