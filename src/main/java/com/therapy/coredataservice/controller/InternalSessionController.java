package com.therapy.coredataservice.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.dto.internal.LiveEntryReceiptDto;
import com.therapy.coredataservice.dto.internal.LiveEntryRequestDto;
import com.therapy.coredataservice.dto.internal.PreviousSummaryResponseDto;
import com.therapy.coredataservice.dto.internal.SessionAiContextResponseDto;
import com.therapy.coredataservice.dto.internal.SessionCompleteRequestDto;
import com.therapy.coredataservice.dto.internal.SessionCompleteResponseDto;
import com.therapy.coredataservice.dto.internal.SessionSummaryPutRequestDto;
import com.therapy.coredataservice.dto.internal.SessionSummaryReceiptDto;
import com.therapy.coredataservice.exception.ProblemCode;
import com.therapy.coredataservice.exception.ProblemException;
import com.therapy.coredataservice.service.InternalSessionService;
import com.therapy.coredataservice.service.InternalSessionService.CompleteArchiveResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/internal/api/v1/sessions")
@Tag(name = "Contract 5: Internal AI & Orchestrator API (Teams 3 & 5)")
@SecurityRequirement(name = "internalServiceKey")
public class InternalSessionController {

    public static final String HEADER_ARCHIVE_SHA256 = "X-Archive-SHA256";
    public static final String HEADER_ARCHIVE_END_EVENT_ID = "X-Archive-End-Event-Id";

    private final InternalSessionService internalSessionService;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public InternalSessionController(
            InternalSessionService internalSessionService,
            ObjectMapper objectMapper,
            Validator validator
    ) {
        this.internalSessionService = internalSessionService;
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    @GetMapping("/{sessionId}/context")
    @Operation(summary = "Fetch anonymized session context, character personality, and animation triggers at session start")
    public ResponseEntity<SessionAiContextResponseDto> getSessionContext(@PathVariable UUID sessionId) {
        return ResponseEntity.ok(internalSessionService.getSessionAiContext(sessionId));
    }

    @GetMapping("/{sessionId}/previous-summary")
    @Operation(summary = "Fetch the latest eligible prior READY summary for this session (or explicit null)")
    public ResponseEntity<PreviousSummaryResponseDto> getPreviousSummary(@PathVariable UUID sessionId) {
        return ResponseEntity.ok(internalSessionService.getPreviousSummary(sessionId));
    }

    @PutMapping("/{sessionId}/entries/{sequenceNumber}")
    @Operation(summary = "Stage one encrypted finalized live utterance in order (LIVE-1)")
    public ResponseEntity<LiveEntryReceiptDto> stageLiveEntry(
            @PathVariable UUID sessionId,
            @PathVariable int sequenceNumber,
            @RequestBody LiveEntryRequestDto request
    ) {
        return ResponseEntity.ok(internalSessionService.stageLiveEntry(sessionId, sequenceNumber, request));
    }

    @PostMapping("/{sessionId}/complete")
    @Operation(summary = "Archive completed session duration and full word-for-word transcript")
    public ResponseEntity<SessionCompleteResponseDto> completeSession(
            @PathVariable UUID sessionId,
            @RequestBody byte[] rawBody
    ) {
        if (rawBody == null || rawBody.length > InternalSessionService.MAX_COMPLETE_PAYLOAD_BYTES) {
            throw new ProblemException(ProblemCode.INVALID);
        }

        SessionCompleteRequestDto request;
        try {
            request = objectMapper.readValue(rawBody, SessionCompleteRequestDto.class);
        } catch (IOException ex) {
            throw new IllegalArgumentException("Malformed /complete JSON payload");
        }

        Set<ConstraintViolation<SessionCompleteRequestDto>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            String message = violations.stream()
                    .map(ConstraintViolation::getMessage)
                    .collect(Collectors.joining("; "));
            throw new IllegalArgumentException(message);
        }

        CompleteArchiveResult result = internalSessionService.completeSessionWithMetadata(sessionId, request);
        ResponseEntity.BodyBuilder responseBuilder = ResponseEntity.ok();
        if (result.archiveSha256() != null) {
            responseBuilder.header(HEADER_ARCHIVE_SHA256, result.archiveSha256());
        }
        if (result.endEventId() != null) {
            responseBuilder.header(HEADER_ARCHIVE_END_EVENT_ID, result.endEventId().toString());
        }
        return responseBuilder.body(result.response());
    }

    @PutMapping("/{sessionId}/summary")
    @Operation(summary = "Store an immutable READY or EMPTY AI summary bound to a sealed archive (LIVE-1)")
    public ResponseEntity<SessionSummaryReceiptDto> putSessionSummary(
            @PathVariable UUID sessionId,
            @RequestBody SessionSummaryPutRequestDto request
    ) {
        return ResponseEntity.ok(internalSessionService.putSessionSummary(sessionId, request));
    }
}
