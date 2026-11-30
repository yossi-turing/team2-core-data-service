package com.therapy.coredataservice.service;

import com.therapy.coredataservice.dto.internal.Team3EndSessionRequestDto;
import com.therapy.coredataservice.dto.internal.Team3SteeringRequestDto;
import com.therapy.coredataservice.dto.session.SessionCreateRequestDto;
import com.therapy.coredataservice.dto.session.SessionNotesPatchDto;
import com.therapy.coredataservice.dto.session.SessionResponseDto;
import com.therapy.coredataservice.dto.session.SessionSteeringRequestDto;
import com.therapy.coredataservice.dto.session.SessionSteeringResponseDto;
import com.therapy.coredataservice.entity.Patient;
import com.therapy.coredataservice.entity.SessionStatus;
import com.therapy.coredataservice.entity.TherapySession;
import com.therapy.coredataservice.exception.ExternalServiceException;
import com.therapy.coredataservice.exception.ForbiddenAccessException;
import com.therapy.coredataservice.exception.ResourceNotFoundException;
import com.therapy.coredataservice.repository.CharacterRepository;
import com.therapy.coredataservice.repository.PatientRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import com.therapy.coredataservice.security.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Business logic for Contract 1.4 (Therapist Session Management, Live Steering, End Session & History).
 * Enforces strict tenant isolation via SecurityUtils.getCurrentTherapistId() and records all access in AuditLogService.
 */
@Service
public class SessionService {

    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    public static final String RESOURCE_TYPE_SESSION = "SESSION";
    public static final String ACTION_CREATE_SESSION = "CREATE_SESSION";
    public static final String ACTION_LIST_PATIENT_SESSIONS = "LIST_PATIENT_SESSIONS";
    public static final String ACTION_READ_SESSION = "READ_SESSION";
    public static final String ACTION_UPDATE_SESSION_NOTES = "UPDATE_SESSION_NOTES";
    public static final String ACTION_LIVE_STEERING = "LIVE_STEERING";
    public static final String ACTION_END_SESSION = "END_SESSION";
    public static final String STEERING_STATUS_FORWARDED = "FORWARDED";

    private final TherapySessionRepository therapySessionRepository;
    private final PatientRepository patientRepository;
    private final CharacterRepository characterRepository;
    private final AuditLogService auditLogService;
    private final Team3AiClient team3AiClient;

    public SessionService(
            TherapySessionRepository therapySessionRepository,
            PatientRepository patientRepository,
            CharacterRepository characterRepository,
            AuditLogService auditLogService,
            Team3AiClient team3AiClient
    ) {
        this.therapySessionRepository = therapySessionRepository;
        this.patientRepository = patientRepository;
        this.characterRepository = characterRepository;
        this.auditLogService = auditLogService;
        this.team3AiClient = team3AiClient;
    }

    @Transactional
    public SessionResponseDto createSession(SessionCreateRequestDto request) {
        UUID therapistId = SecurityUtils.getCurrentTherapistId();
        Patient patient = findOwnedPatientOrThrow(request.getPatientId(), therapistId);

        if (!characterRepository.existsById(request.getCharacterId())) {
            throw new ResourceNotFoundException("Character not found: " + request.getCharacterId());
        }

        TherapySession session = new TherapySession();
        session.setPatientId(patient.getId());
        session.setTherapistId(therapistId);
        session.setCharacterId(request.getCharacterId());
        session.setStatus(SessionStatus.CREATED);
        session.setSessionGoals(request.getSessionGoals());
        session.setFocusTopics(request.getFocusTopics());
        session.setSensitiveBoundaries(request.getSensitiveBoundaries());

        TherapySession saved = therapySessionRepository.save(session);
        auditLogService.logAction(
                therapistId,
                ACTION_CREATE_SESSION,
                RESOURCE_TYPE_SESSION,
                saved.getId() != null ? saved.getId().toString() : null
        );
        return SessionResponseDto.from(saved);
    }

    @Transactional
    public List<SessionResponseDto> listPatientSessions(UUID patientId) {
        UUID therapistId = SecurityUtils.getCurrentTherapistId();
        Patient patient = findOwnedPatientOrThrow(patientId, therapistId);

        List<SessionResponseDto> sessions = therapySessionRepository
                .findAllByPatientIdAndTherapistIdOrderByStartedAtDesc(patient.getId(), therapistId)
                .stream()
                .map(SessionResponseDto::from)
                .toList();

        auditLogService.logAction(
                therapistId,
                ACTION_LIST_PATIENT_SESSIONS,
                RESOURCE_TYPE_SESSION,
                patient.getId().toString()
        );
        return sessions;
    }

    @Transactional
    public SessionResponseDto getSessionById(UUID sessionId) {
        UUID therapistId = SecurityUtils.getCurrentTherapistId();
        TherapySession session = findOwnedSessionOrThrow(sessionId, therapistId);

        SessionResponseDto response = SessionResponseDto.from(session);
        auditLogService.logAction(
                therapistId,
                ACTION_READ_SESSION,
                RESOURCE_TYPE_SESSION,
                session.getId().toString()
        );
        return response;
    }

    @Transactional
    public SessionResponseDto updateSessionNotes(UUID sessionId, SessionNotesPatchDto request) {
        UUID therapistId = SecurityUtils.getCurrentTherapistId();
        TherapySession session = findOwnedSessionOrThrow(sessionId, therapistId);

        session.setTherapistSessionNotes(request.getTherapistSessionNotes());
        TherapySession saved = therapySessionRepository.save(session);

        SessionResponseDto response = SessionResponseDto.from(saved);
        auditLogService.logAction(
                therapistId,
                ACTION_UPDATE_SESSION_NOTES,
                RESOURCE_TYPE_SESSION,
                saved.getId().toString()
        );
        return response;
    }

    @Transactional
    public SessionSteeringResponseDto sendLiveSteering(UUID sessionId, SessionSteeringRequestDto request) {
        UUID therapistId = SecurityUtils.getCurrentTherapistId();
        TherapySession session = findOwnedSessionOrThrow(sessionId, therapistId);

        if (session.getStatus() == SessionStatus.COMPLETED) {
            throw new IllegalArgumentException("Cannot send live steering to a completed session: " + sessionId);
        }

        Instant issuedAt = Instant.now();
        Team3SteeringRequestDto outboundPayload = new Team3SteeringRequestDto(
                UUID.randomUUID(),
                request.instruction(),
                request.desiredTone(),
                request.suggestedAnimationTriggerId(),
                issuedAt
        );

        team3AiClient.forwardSteering(sessionId, outboundPayload);

        auditLogService.logAction(
                therapistId,
                ACTION_LIVE_STEERING,
                RESOURCE_TYPE_SESSION,
                sessionId.toString()
        );

        return new SessionSteeringResponseDto(sessionId, STEERING_STATUS_FORWARDED, issuedAt);
    }

    @Transactional
    public SessionResponseDto endSession(UUID sessionId) {
        UUID therapistId = SecurityUtils.getCurrentTherapistId();
        TherapySession session = findOwnedSessionOrThrow(sessionId, therapistId);

        if (session.getStatus() == SessionStatus.COMPLETED) {
            throw new IllegalArgumentException("Therapy session is already completed: " + sessionId);
        }

        Instant endedAt = Instant.now();
        Instant startedAt = session.getStartedAt() != null ? session.getStartedAt() : endedAt;
        long durationSeconds = Math.max(0L, Duration.between(startedAt, endedAt).getSeconds());

        session.setStartedAt(startedAt);
        session.setEndedAt(endedAt);
        session.setDurationSeconds(durationSeconds);
        session.setStatus(SessionStatus.COMPLETED);

        TherapySession saved = therapySessionRepository.save(session);

        Team3EndSessionRequestDto outboundPayload = new Team3EndSessionRequestDto(
                UUID.randomUUID(),
                startedAt,
                endedAt,
                durationSeconds
        );
        try {
            team3AiClient.notifySessionEnded(sessionId, outboundPayload);
        } catch (ExternalServiceException ex) {
            log.error("Session {} was marked COMPLETED in DB, but outbound Team 3 end notification failed: {}",
                    sessionId, ex.getMessage(), ex);
        }

        auditLogService.logAction(
                therapistId,
                ACTION_END_SESSION,
                RESOURCE_TYPE_SESSION,
                saved.getId().toString()
        );

        return SessionResponseDto.from(saved);
    }

    private Patient findOwnedPatientOrThrow(UUID patientId, UUID therapistId) {
        return patientRepository.findByIdAndTherapistId(patientId, therapistId)
                .orElseGet(() -> {
                    if (patientRepository.existsById(patientId)) {
                        throw new ForbiddenAccessException("Access denied to patient: " + patientId);
                    }
                    throw new ResourceNotFoundException("Patient not found: " + patientId);
                });
    }

    private TherapySession findOwnedSessionOrThrow(UUID sessionId, UUID therapistId) {
        return therapySessionRepository.findByIdAndTherapistId(sessionId, therapistId)
                .orElseGet(() -> {
                    if (therapySessionRepository.existsById(sessionId)) {
                        throw new ForbiddenAccessException("Access denied to therapy session: " + sessionId);
                    }
                    throw new ResourceNotFoundException("Therapy session not found: " + sessionId);
                });
    }
}
