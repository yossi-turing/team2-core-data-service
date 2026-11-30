package com.therapy.coredataservice.controller;

import com.therapy.coredataservice.dto.session.SessionCreateRequestDto;
import com.therapy.coredataservice.dto.session.SessionNotesPatchDto;
import com.therapy.coredataservice.dto.session.SessionResponseDto;
import com.therapy.coredataservice.dto.session.SessionSteeringRequestDto;
import com.therapy.coredataservice.dto.session.SessionSteeringResponseDto;
import com.therapy.coredataservice.service.SessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Contract 1: Therapy Sessions (Team 1)")
@SecurityRequirement(name = "bearerAuth")
public class SessionController {

    private final SessionService sessionService;

    public SessionController(SessionService sessionService) {
        this.sessionService = sessionService;
    }

    @PostMapping("/sessions")
    @Operation(summary = "Create a new therapy session with goals, focus topics, and sensitive boundaries")
    public ResponseEntity<SessionResponseDto> createSession(@Valid @RequestBody SessionCreateRequestDto request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessionService.createSession(request));
    }

    @GetMapping("/patients/{patientId}/sessions")
    @Operation(summary = "Get chronological session history for a patient")
    public ResponseEntity<List<SessionResponseDto>> listPatientSessions(@PathVariable UUID patientId) {
        return ResponseEntity.ok(sessionService.listPatientSessions(patientId));
    }

    @GetMapping("/sessions/{sessionId}")
    @Operation(summary = "Get full session details including word-for-word transcript and therapist notes")
    public ResponseEntity<SessionResponseDto> getSession(@PathVariable UUID sessionId) {
        return ResponseEntity.ok(sessionService.getSessionById(sessionId));
    }

    @PatchMapping("/sessions/{sessionId}/notes")
    @Operation(summary = "Update manual therapist notes for a session")
    public ResponseEntity<SessionResponseDto> updateSessionNotes(
            @PathVariable UUID sessionId,
            @Valid @RequestBody SessionNotesPatchDto request
    ) {
        return ResponseEntity.ok(sessionService.updateSessionNotes(sessionId, request));
    }

    @PostMapping("/sessions/{sessionId}/steering")
    @Operation(summary = "Send live steering instruction from therapist to character (forwarded immediately to Team 3 AI Engine)")
    public ResponseEntity<SessionSteeringResponseDto> sendLiveSteering(
            @PathVariable UUID sessionId,
            @Valid @RequestBody SessionSteeringRequestDto request
    ) {
        return ResponseEntity.ok(sessionService.sendLiveSteering(sessionId, request));
    }

    @PostMapping("/sessions/{sessionId}/end")
    @Operation(summary = "End an active session initiated by the therapist (sets status to COMPLETED and notifies Team 3 AI Engine)")
    public ResponseEntity<SessionResponseDto> endSession(@PathVariable UUID sessionId) {
        return ResponseEntity.ok(sessionService.endSession(sessionId));
    }
}
