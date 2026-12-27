package com.therapy.coredataservice.dto.internal;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Set;
import java.util.UUID;

/**
 * Contract 5 R2 · LIVE-1 receipt returned by Team 3 for outbound POST /steering.
 * Accepted status values: {@code QUEUED}, {@code STALE}, {@code DUPLICATE}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SteeringReceiptDto(
        String status,
        UUID eventId,
        Long revision
) {
    public static final Set<String> VALID_STATUSES = Set.of("QUEUED", "STALE", "DUPLICATE");

    public boolean isValidStatus() {
        return status != null && VALID_STATUSES.contains(status);
    }
}
