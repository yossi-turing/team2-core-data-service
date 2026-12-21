package com.therapy.coredataservice.dto.internal;

import java.util.UUID;

/**
 * Contract 5 R2 · LIVE-1 response receipt for PUT /internal/api/v1/sessions/{sessionId}/entries/{sequenceNumber}.
 */
public record LiveEntryReceiptDto(
        UUID sessionId,
        int sequenceNumber,
        UUID turnId
) {
}
