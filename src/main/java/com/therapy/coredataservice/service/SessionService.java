package com.therapy.coredataservice.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.therapy.coredataservice.dto.internal.Team3EndSessionRequestDto;
import com.therapy.coredataservice.dto.internal.Team3SteeringRequestDto;
import com.therapy.coredataservice.dto.session.SessionCreateRequestDto;
import com.therapy.coredataservice.dto.session.SessionNotesPatchDto;
import com.therapy.coredataservice.dto.session.SessionResponseDto;
import com.therapy.coredataservice.dto.session.SessionSteeringRequestDto;
import com.therapy.coredataservice.dto.session.SessionSteeringResponseDto;
import com.therapy.coredataservice.entity.ArchivePhase;
import com.therapy.coredataservice.entity.OutboundEvent;
import com.therapy.coredataservice.entity.OutboundEventType;
import com.therapy.coredataservice.entity.OutboundStatus;
import com.therapy.coredataservice.entity.Patient;
import com.therapy.coredataservice.entity.SessionStatus;
import com.therapy.coredataservice.entity.SummaryStatus;
import com.therapy.coredataservice.entity.TherapySession;
import com.therapy.coredataservice.exception.ForbiddenAccessException;
import com.therapy.coredataservice.exception.ResourceNotFoundException;
import com.therapy.coredataservice.repository.CharacterRepository;
import com.therapy.coredataservice.repository.OutboundEventRepository;
import com.therapy.coredataservice.repository.PatientRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import com.therapy.coredataservice.security.SecurityUtils;
import com.therapy.coredataservice.websocket.LiveTranscriptBroadcaster;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

/**
 * Business logic for Contract 1.4 (Therapist Session Management, Live Steering, End Session & History).
 * Enforces strict tenant isolation via SecurityUtils.getCurrentTherapistId(), records all access in
 * AuditLogService, and uses a Transactional Outbox to dispatch outbound Team 3 events after commit.
 */
@Service
public class SessionService {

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
    private final OutboundEventRepository outboundEventRepository;
    private final OutboundEventDispatcher outboundEventDispatcher;
    private final ObjectMapper objectMapper;
    private final LiveTranscriptBroadcaster liveTranscriptBroadcaster;

    public SessionService(
            TherapySessionRepository therapySessionRepository,
            PatientRepository patientRepository,
            CharacterRepository characterRepository,
            AuditLogService auditLogService,
            OutboundEventRepository outboundEventRepository,
            OutboundEventDispatcher outboundEventDispatcher,
            ObjectMapper objectMapper
    ) {
        this(
                therapySessionRepository,
                patientRepository,
                characterRepository,
                auditLogService,
                outboundEventRepository,
                outboundEventDispatcher,
                objectMapper,
                null
        );
    }

    @Autowired
    public SessionService(
            TherapySessionRepository therapySessionRepository,
            PatientRepository patientRepository,
            CharacterRepository characterRepository,
            AuditLogService auditLogService,
            OutboundEventRepository outboundEventRepository,
            OutboundEventDispatcher outboundEventDispatcher,
            ObjectMapper objectMapper,
            LiveTranscriptBroadcaster liveTranscriptBroadcaster
    ) {
        this.therapySessionRepository = therapySessionRepository;
        this.patientRepository = patientRepository;
        this.characterRepository = characterRepository;
        this.auditLogService = auditLogService;
        this.outboundEventRepository = outboundEventRepository;
        this.outboundEventDispatcher = outboundEventDispatcher;
        this.objectMapper = objectMapper;
        this.liveTranscriptBroadcaster = liveTranscriptBroadcaster;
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
        TherapySession session = findOwnedSessionForUpdateOrThrow(sessionId, therapistId);

        if (session.getStatus() == SessionStatus.COMPLETED || session.getArchivePhase() != ArchivePhase.OPEN) {
            throw new IllegalArgumentException("Cannot send live steering to a completed session: " + sessionId);
        }

        long steeringRevision = session.getLastSteeringRevision() + 1;
        session.setLastSteeringRevision(steeringRevision);
        therapySessionRepository.save(session);

        Instant issuedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        UUID eventId = UUID.randomUUID();
        Team3SteeringRequestDto outboundPayload = new Team3SteeringRequestDto(
                eventId,
                request.instruction(),
                request.desiredTone(),
                request.suggestedAnimationTriggerId(),
                issuedAt
        );

        OutboundEvent savedEvent = saveOutboundEvent(
                sessionId,
                eventId,
                OutboundEventType.STEERING,
                outboundPayload,
                issuedAt
        );

        auditLogService.logAction(
                therapistId,
                ACTION_LIVE_STEERING,
                RESOURCE_TYPE_SESSION,
                sessionId.toString()
        );

        UUID outboundEventId = savedEvent != null ? savedEvent.getId() : null;
        runAfterCommit(() -> outboundEventDispatcher.dispatchSteering(
                outboundEventId,
                sessionId,
                steeringRevision,
                outboundPayload
        ));

        return new SessionSteeringResponseDto(sessionId, STEERING_STATUS_FORWARDED, issuedAt);
    }

    @Transactional
    public SessionResponseDto endSession(UUID sessionId) {
        UUID therapistId = SecurityUtils.getCurrentTherapistId();
        TherapySession session = findOwnedSessionForUpdateOrThrow(sessionId, therapistId);

        if (session.getStatus() == SessionStatus.COMPLETED) {
            throw new IllegalArgumentException("Therapy session is already completed: " + sessionId);
        }

        Instant endedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        // Contract 5 R2 · LIVE-1 (Action 5): if cancelled while still CREATED, mark COMPLETED/SEALED
        // locally with EMPTY summary and do NOT write an Outbox event or call Team 3.
        if (session.getStatus() == SessionStatus.CREATED) {
            session.setStartedAt(endedAt);
            session.setEndedAt(endedAt);
            session.setDurationSeconds(0L);
            session.setStatus(SessionStatus.COMPLETED);
            session.setArchivePhase(ArchivePhase.SEALED);
            session.setSummaryStatus(SummaryStatus.EMPTY);

            TherapySession saved = therapySessionRepository.save(session);
            auditLogService.logAction(
                    therapistId,
                    ACTION_END_SESSION,
                    RESOURCE_TYPE_SESSION,
                    saved.getId().toString()
            );
            runAfterCommit(() -> broadcastSessionEndedIfConfigured(sessionId));
            return SessionResponseDto.from(saved);
        }

        Instant startedAt = session.getStartedAt() != null
                ? session.getStartedAt().truncatedTo(ChronoUnit.MILLIS)
                : endedAt;
        long durationSeconds = Math.max(0L, Duration.between(startedAt, endedAt).getSeconds());
        UUID endEventId = session.getEndEventId() != null ? session.getEndEventId() : UUID.randomUUID();

        session.setStartedAt(startedAt);
        session.setEndedAt(endedAt);
        session.setDurationSeconds(durationSeconds);
        session.setStatus(SessionStatus.COMPLETED);
        session.setEndEventId(endEventId);
        session.setArchivePhase(ArchivePhase.DRAINING);

        TherapySession saved = therapySessionRepository.save(session);

        Team3EndSessionRequestDto outboundPayload = new Team3EndSessionRequestDto(
                endEventId,
                startedAt,
                endedAt,
                durationSeconds
        );
        OutboundEvent savedEvent = saveOutboundEvent(
                sessionId,
                endEventId,
                OutboundEventType.END,
                outboundPayload,
                endedAt
        );

        auditLogService.logAction(
                therapistId,
                ACTION_END_SESSION,
                RESOURCE_TYPE_SESSION,
                saved.getId().toString()
        );

        UUID outboundEventId = savedEvent != null ? savedEvent.getId() : null;
        runAfterCommit(() -> {
            broadcastSessionEndedIfConfigured(sessionId);
            outboundEventDispatcher.dispatchEndWithRetry(
                    outboundEventId,
                    sessionId,
                    outboundPayload
            );
        });

        return SessionResponseDto.from(saved);
    }

    private void broadcastSessionEndedIfConfigured(UUID sessionId) {
        if (liveTranscriptBroadcaster != null) {
            liveTranscriptBroadcaster.broadcastSessionEnded(sessionId);
        }
    }

    private OutboundEvent saveOutboundEvent(
            UUID sessionId,
            UUID eventId,
            OutboundEventType type,
            Object payload,
            Instant createdAt
    ) {
        OutboundEvent event = new OutboundEvent();
        event.setSessionId(sessionId);
        event.setEventId(eventId);
        event.setType(type);
        event.setPayloadJson(serializePayload(payload));
        event.setStatus(OutboundStatus.PENDING);
        event.setAttempts(0);
        event.setCreatedAt(createdAt);
        return outboundEventRepository.save(event);
    }

    private String serializePayload(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbound event payload", ex);
        }
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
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

    private TherapySession findOwnedSessionForUpdateOrThrow(UUID sessionId, UUID therapistId) {
        TherapySession session = therapySessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Therapy session not found: " + sessionId));
        if (!therapistId.equals(session.getTherapistId())) {
            throw new ForbiddenAccessException("Access denied to therapy session: " + sessionId);
        }
        return session;
    }
}
