package com.therapy.coredataservice.dto.internal;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): error body returned ONLY on the internal LIVE-1 paths
 * ({@code /internal/api/v1/**}). Team 1 paths ({@code /api/v1/**}) keep using {@code ApiErrorResponse}.
 * <p>
 * Shape: {@code { "code": "...", "expectedSequence": ... }} where {@code expectedSequence} is present
 * only when {@code code == "GAP"}.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProblemDto(String code, Integer expectedSequence) {

    public static ProblemDto of(String code) {
        return new ProblemDto(code, null);
    }

    public static ProblemDto gap(int expectedSequence) {
        return new ProblemDto("GAP", expectedSequence);
    }
}
