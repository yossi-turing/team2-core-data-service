package com.therapy.coredataservice.exception;

import org.springframework.http.HttpStatus;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): the closed set of error codes for internal LIVE-1 paths,
 * each mapped to the HTTP status the contract returns.
 */
public enum ProblemCode {
    INVALID(HttpStatus.BAD_REQUEST),
    UNAUTHORIZED(HttpStatus.UNAUTHORIZED),
    FORBIDDEN(HttpStatus.FORBIDDEN),
    NOT_FOUND(HttpStatus.NOT_FOUND),
    NOT_ACTIVE(HttpStatus.CONFLICT),
    GAP(HttpStatus.CONFLICT),
    CONFLICT(HttpStatus.CONFLICT),
    ARCHIVE_PENDING(HttpStatus.CONFLICT),
    CLOSED(HttpStatus.GONE),
    BUSY(HttpStatus.TOO_MANY_REQUESTS),
    UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE);

    private final HttpStatus status;

    ProblemCode(HttpStatus status) {
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
