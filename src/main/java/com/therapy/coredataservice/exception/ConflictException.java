package com.therapy.coredataservice.exception;

/**
 * Thrown when a request conflicts with the current state of a resource (mapped to 409 Conflict).
 * Example: POST /internal/api/v1/sessions/{id}/complete with a different transcript for an already archived session.
 */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
