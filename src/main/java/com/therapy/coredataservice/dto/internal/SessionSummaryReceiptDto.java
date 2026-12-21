package com.therapy.coredataservice.dto.internal;

import com.therapy.coredataservice.entity.SummaryStatus;

import java.util.UUID;

/**
 * Contract 5 R2 · LIVE-1 receipt DTO for PUT /internal/api/v1/sessions/{sessionId}/summary.
 * Deliberately omits the sensitive summary text from the receipt.
 */
public record SessionSummaryReceiptDto(
        UUID sessionId,
        UUID endEventId,
        int lastSequenceNumber,
        SummaryStatus status
) {
}
