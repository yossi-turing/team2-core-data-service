package com.therapy.coredataservice.exception;

import com.therapy.coredataservice.dto.internal.ProblemDto;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): maps {@link ProblemException} thrown by internal LIVE-1
 * handlers to the {@link ProblemDto} body ({@code { "code", "expectedSequence" }}).
 * <p>
 * This advice handles ONLY {@link ProblemException}, so Team 1 paths ({@code /api/v1/**}) keep
 * returning {@code ApiErrorResponse} via {@code GlobalExceptionHandler}, unchanged.
 */
@RestControllerAdvice
@Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
public class ProblemExceptionHandler {

    @ExceptionHandler(ProblemException.class)
    public ResponseEntity<ProblemDto> handleProblem(ProblemException ex) {
        ProblemDto body = new ProblemDto(ex.getCode().name(), ex.getExpectedSequence());
        return ResponseEntity.status(ex.getCode().status()).body(body);
    }
}
