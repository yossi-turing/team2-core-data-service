package com.therapy.coredataservice.dto.internal;

import com.therapy.coredataservice.entity.SummaryStatus;

import java.util.UUID;

/**
 * Contract 5 R2 · LIVE-1 request DTO for PUT /internal/api/v1/sessions/{sessionId}/summary.
 */
public record SessionSummaryPutRequestDto(
        UUID endEventId,
        Integer lastSequenceNumber,
        String archiveSha256,
        SummaryStatus status,
        String aiSummary
) {
}
