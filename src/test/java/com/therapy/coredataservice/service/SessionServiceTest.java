package com.therapy.coredataservice.service;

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
import com.therapy.coredataservice.entity.Patient;
import com.therapy.coredataservice.entity.SessionStatus;
import com.therapy.coredataservice.entity.SpeakerType;
import com.therapy.coredataservice.entity.SummaryStatus;
import com.therapy.coredataservice.entity.TherapySession;
import com.therapy.coredataservice.entity.TranscriptEntry;
import com.therapy.coredataservice.exception.ExternalServiceException;
import com.therapy.coredataservice.exception.ForbiddenAccessException;
import com.therapy.coredataservice.exception.ResourceNotFoundException;
import com.therapy.coredataservice.repository.CharacterRepository;
import com.therapy.coredataservice.repository.OutboundEventRepository;
import com.therapy.coredataservice.repository.PatientRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import com.therapy.coredataservice.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SessionServiceTest {

    @Mock
    private TherapySessionRepository therapySessionRepository;

    @Mock
    private PatientRepository patientRepository;

    @Mock
    private CharacterRepository characterRepository;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private OutboundEventRepository outboundEventRepository;

    @Mock
    private OutboundEventDispatcher outboundEventDispatcher;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @InjectMocks
    private SessionService sessionService;

    private UUID therapistId;
    private UUID patientId;

    @BeforeEach
    void setUp() {
        therapistId = UUID.randomUUID();
        patientId = UUID.randomUUID();
        authenticateAsTherapist(therapistId);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void createSessionSavesSessionWithCreatedStatusAndLogsAudit() {
        Patient patient = buildPatient(patientId, therapistId);
        UUID generatedSessionId = UUID.randomUUID();

        when(patientRepository.findByIdAndTherapistId(patientId, therapistId)).thenReturn(Optional.of(patient));
        when(characterRepository.existsById("char_astro")).thenReturn(true);
        when(therapySessionRepository.save(any(TherapySession.class))).thenAnswer(invocation -> {
            TherapySession s = invocation.getArgument(0);
            s.setId(generatedSessionId);
            return s;
        });

        SessionCreateRequestDto request = new SessionCreateRequestDto(
                patientId,
                "char_astro",
                "לעודד את נועם לשתף חוויה אחת מההפסקה",
                "משחקים משותפים בהפסקה",
                "להימנע משאלות על מעבר הדירה"
        );

        SessionResponseDto response = sessionService.createSession(request);

        assertThat(response.getId()).isEqualTo(generatedSessionId);
        assertThat(response.getPatientId()).isEqualTo(patientId);
        assertThat(response.getCharacterId()).isEqualTo("char_astro");
        assertThat(response.getStatus()).isEqualTo(SessionStatus.CREATED);
        assertThat(response.getSessionGoals()).isEqualTo("לעודד את נועם לשתף חוויה אחת מההפסקה");
        assertThat(response.getFocusTopics()).isEqualTo("משחקים משותפים בהפסקה");
        assertThat(response.getSensitiveBoundaries()).isEqualTo("להימנע משאלות על מעבר הדירה");
        assertThat(response.getTranscript()).isEmpty();

        ArgumentCaptor<TherapySession> captor = ArgumentCaptor.forClass(TherapySession.class);
        verify(therapySessionRepository).save(captor.capture());
        assertThat(captor.getValue().getTherapistId()).isEqualTo(therapistId);

        verify(auditLogService).logAction(
                therapistId,
                SessionService.ACTION_CREATE_SESSION,
                SessionService.RESOURCE_TYPE_SESSION,
                generatedSessionId.toString()
        );
    }

    @Test
    void createSessionThrowsForbiddenWhenNoAuthenticatedTherapist() {
        SecurityContextHolder.clearContext();
        SessionCreateRequestDto request = new SessionCreateRequestDto(
                patientId, "char_astro", "מטרות", null, null
        );

        assertThatThrownBy(() -> sessionService.createSession(request))
                .isInstanceOf(ForbiddenAccessException.class);

        verifyNoInteractions(patientRepository, characterRepository, therapySessionRepository, auditLogService);
    }

    @Test
    void createSessionThrowsNotFoundWhenPatientDoesNotExist() {
        when(patientRepository.findByIdAndTherapistId(patientId, therapistId)).thenReturn(Optional.empty());
        when(patientRepository.existsById(patientId)).thenReturn(false);

        SessionCreateRequestDto request = new SessionCreateRequestDto(
                patientId, "char_astro", "מטרות", null, null
        );

        assertThatThrownBy(() -> sessionService.createSession(request))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining(patientId.toString());

        verify(therapySessionRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void createSessionThrowsForbiddenWhenPatientBelongsToAnotherTherapist() {
        when(patientRepository.findByIdAndTherapistId(patientId, therapistId)).thenReturn(Optional.empty());
        when(patientRepository.existsById(patientId)).thenReturn(true);

        SessionCreateRequestDto request = new SessionCreateRequestDto(
                patientId, "char_astro", "מטרות", null, null
        );

        assertThatThrownBy(() -> sessionService.createSession(request))
                .isInstanceOf(ForbiddenAccessException.class)
                .hasMessageContaining(patientId.toString());

        verify(therapySessionRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void createSessionThrowsNotFoundWhenCharacterDoesNotExist() {
        Patient patient = buildPatient(patientId, therapistId);
        when(patientRepository.findByIdAndTherapistId(patientId, therapistId)).thenReturn(Optional.of(patient));
        when(characterRepository.existsById("char_unknown")).thenReturn(false);

        SessionCreateRequestDto request = new SessionCreateRequestDto(
                patientId, "char_unknown", "מטרות", null, null
        );

        assertThatThrownBy(() -> sessionService.createSession(request))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("char_unknown");

        verify(therapySessionRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void listPatientSessionsReturnsChronologicalSessionsAndLogsAudit() {
        Patient patient = buildPatient(patientId, therapistId);
        TherapySession newer = buildSession(UUID.randomUUID(), patientId, therapistId, SessionStatus.COMPLETED);
        newer.setStartedAt(Instant.parse("2026-11-20T15:00:00Z"));
        TherapySession older = buildSession(UUID.randomUUID(), patientId, therapistId, SessionStatus.COMPLETED);
        older.setStartedAt(Instant.parse("2026-11-10T15:00:00Z"));

        when(patientRepository.findByIdAndTherapistId(patientId, therapistId)).thenReturn(Optional.of(patient));
        when(therapySessionRepository.findAllByPatientIdAndTherapistIdOrderByStartedAtDesc(patientId, therapistId))
                .thenReturn(List.of(newer, older));

        List<SessionResponseDto> results = sessionService.listPatientSessions(patientId);

        assertThat(results).hasSize(2);
        assertThat(results.get(0).getId()).isEqualTo(newer.getId());
        assertThat(results.get(1).getId()).isEqualTo(older.getId());

        verify(auditLogService).logAction(
                therapistId,
                SessionService.ACTION_LIST_PATIENT_SESSIONS,
                SessionService.RESOURCE_TYPE_SESSION,
                patientId.toString()
        );
    }

    @Test
    void listPatientSessionsThrowsForbiddenWhenPatientBelongsToAnotherTherapist() {
        when(patientRepository.findByIdAndTherapistId(patientId, therapistId)).thenReturn(Optional.empty());
        when(patientRepository.existsById(patientId)).thenReturn(true);

        assertThatThrownBy(() -> sessionService.listPatientSessions(patientId))
                .isInstanceOf(ForbiddenAccessException.class);

        verifyNoInteractions(therapySessionRepository, auditLogService);
    }

    @Test
    void getSessionByIdReturnsFullSessionWithSortedTranscriptAndLogsAudit() {
        UUID sessionId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.COMPLETED);
        session.setTherapistSessionNotes("הערה קלינית");

        TranscriptEntry second = new TranscriptEntry();
        second.setSequenceNumber(2);
        second.setTimestamp(Instant.parse("2026-11-10T16:00:19Z"));
        second.setSpeaker(SpeakerType.CHILD);
        second.setContent("בניתי חללית מלגו.");

        TranscriptEntry first = new TranscriptEntry();
        first.setSequenceNumber(1);
        first.setTimestamp(Instant.parse("2026-11-10T16:00:05Z"));
        first.setSpeaker(SpeakerType.CHARACTER);
        first.setContent("היי נועם!");
        first.setTtsDirectives("שמח, נלהב");
        first.setAnimationTriggerId("WAVE_HELLO");

        session.setTranscript(List.of(second, first));

        when(therapySessionRepository.findByIdAndTherapistId(sessionId, therapistId))
                .thenReturn(Optional.of(session));

        SessionResponseDto response = sessionService.getSessionById(sessionId);

        assertThat(response.getId()).isEqualTo(sessionId);
        assertThat(response.getTherapistSessionNotes()).isEqualTo("הערה קלינית");
        assertThat(response.getTranscript()).hasSize(2);
        assertThat(response.getTranscript().get(0).getSequenceNumber()).isEqualTo(1);
        assertThat(response.getTranscript().get(0).getSpeaker()).isEqualTo(SpeakerType.CHARACTER);
        assertThat(response.getTranscript().get(0).getAnimationTriggerId()).isEqualTo("WAVE_HELLO");
        assertThat(response.getTranscript().get(1).getSequenceNumber()).isEqualTo(2);
        assertThat(response.getTranscript().get(1).getSpeaker()).isEqualTo(SpeakerType.CHILD);

        verify(auditLogService).logAction(
                therapistId,
                SessionService.ACTION_READ_SESSION,
                SessionService.RESOURCE_TYPE_SESSION,
                sessionId.toString()
        );
    }

    @Test
    void getSessionByIdThrowsForbiddenWhenSessionBelongsToAnotherTherapist() {
        UUID sessionId = UUID.randomUUID();
        when(therapySessionRepository.findByIdAndTherapistId(sessionId, therapistId)).thenReturn(Optional.empty());
        when(therapySessionRepository.existsById(sessionId)).thenReturn(true);

        assertThatThrownBy(() -> sessionService.getSessionById(sessionId))
                .isInstanceOf(ForbiddenAccessException.class);

        verifyNoInteractions(auditLogService);
    }

    @Test
    void getSessionByIdThrowsNotFoundWhenSessionDoesNotExist() {
        UUID sessionId = UUID.randomUUID();
        when(therapySessionRepository.findByIdAndTherapistId(sessionId, therapistId)).thenReturn(Optional.empty());
        when(therapySessionRepository.existsById(sessionId)).thenReturn(false);

        assertThatThrownBy(() -> sessionService.getSessionById(sessionId))
                .isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(auditLogService);
    }

    @Test
    void updateSessionNotesSavesUpdatedNotesAndLogsAudit() {
        UUID sessionId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.COMPLETED);

        when(therapySessionRepository.findByIdAndTherapistId(sessionId, therapistId))
                .thenReturn(Optional.of(session));
        when(therapySessionRepository.save(any(TherapySession.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        SessionNotesPatchDto patch = new SessionNotesPatchDto("נועם שיתף פעולה יפה סביב נושא ההפסקות.");
        SessionResponseDto response = sessionService.updateSessionNotes(sessionId, patch);

        assertThat(response.getId()).isEqualTo(sessionId);
        assertThat(response.getTherapistSessionNotes()).isEqualTo("נועם שיתף פעולה יפה סביב נושא ההפסקות.");

        verify(therapySessionRepository).save(session);
        verify(auditLogService).logAction(
                therapistId,
                SessionService.ACTION_UPDATE_SESSION_NOTES,
                SessionService.RESOURCE_TYPE_SESSION,
                sessionId.toString()
        );
    }

    @Test
    void updateSessionNotesThrowsForbiddenWhenSessionBelongsToAnotherTherapist() {
        UUID sessionId = UUID.randomUUID();
        when(therapySessionRepository.findByIdAndTherapistId(sessionId, therapistId)).thenReturn(Optional.empty());
        when(therapySessionRepository.existsById(sessionId)).thenReturn(true);

        assertThatThrownBy(() -> sessionService.updateSessionNotes(sessionId, new SessionNotesPatchDto("הערה")))
                .isInstanceOf(ForbiddenAccessException.class);

        verify(therapySessionRepository, never()).save(any());
        verifyNoInteractions(auditLogService);
    }

    @Test
    void sendLiveSteeringWritesOutboxIncrementsRevisionDispatchesAndLogsAudit() {
        UUID sessionId = UUID.randomUUID();
        UUID outboundRowId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.ACTIVE);
        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(session));
        when(outboundEventRepository.save(any(OutboundEvent.class))).thenAnswer(inv -> {
            OutboundEvent ev = inv.getArgument(0);
            ev.setId(outboundRowId);
            return ev;
        });

        SessionSteeringRequestDto request = new SessionSteeringRequestDto(
                "תעודד את הילד לשתף מה הוא הרגיש בהפסקה",
                "חם, מרגיע",
                "talk_calm"
        );

        SessionSteeringResponseDto response = sessionService.sendLiveSteering(sessionId, request);

        assertThat(response.sessionId()).isEqualTo(sessionId);
        assertThat(response.status()).isEqualTo(SessionService.STEERING_STATUS_FORWARDED);
        assertThat(response.forwardedAt()).isNotNull();
        assertThat(response.forwardedAt().getNano() % 1_000_000).isZero();
        assertThat(session.getLastSteeringRevision()).isEqualTo(1L);

        ArgumentCaptor<OutboundEvent> outboxCaptor = ArgumentCaptor.forClass(OutboundEvent.class);
        verify(outboundEventRepository).save(outboxCaptor.capture());
        assertThat(outboxCaptor.getValue().getType()).isEqualTo(OutboundEventType.STEERING);
        assertThat(outboxCaptor.getValue().getSessionId()).isEqualTo(sessionId);

        ArgumentCaptor<Team3SteeringRequestDto> captor = ArgumentCaptor.forClass(Team3SteeringRequestDto.class);
        verify(outboundEventDispatcher).dispatchSteering(eq(outboundRowId), eq(sessionId), eq(1L), captor.capture());
        Team3SteeringRequestDto forwarded = captor.getValue();
        assertThat(forwarded.eventId()).isNotNull();
        assertThat(forwarded.instruction()).isEqualTo("תעודד את הילד לשתף מה הוא הרגיש בהפסקה");
        assertThat(forwarded.desiredTone()).isEqualTo("חם, מרגיע");
        assertThat(forwarded.suggestedAnimationTriggerId()).isEqualTo("talk_calm");
        assertThat(forwarded.issuedAt()).isEqualTo(response.forwardedAt());

        verify(auditLogService).logAction(
                therapistId,
                SessionService.ACTION_LIVE_STEERING,
                SessionService.RESOURCE_TYPE_SESSION,
                sessionId.toString()
        );
    }

    @Test
    void sendLiveSteeringRejectsCompletedSession() {
        UUID sessionId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.COMPLETED);
        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(session));

        assertThatThrownBy(() -> sessionService.sendLiveSteering(
                sessionId,
                new SessionSteeringRequestDto("הנחיה", null, null)
        ))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("completed");

        verifyNoInteractions(outboundEventRepository, outboundEventDispatcher, auditLogService);
    }

    @Test
    void sendLiveSteeringThrowsForbiddenForOtherTherapist() {
        UUID sessionId = UUID.randomUUID();
        TherapySession otherSession = buildSession(sessionId, patientId, UUID.randomUUID(), SessionStatus.ACTIVE);
        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(otherSession));

        assertThatThrownBy(() -> sessionService.sendLiveSteering(
                sessionId,
                new SessionSteeringRequestDto("הנחיה", null, null)
        )).isInstanceOf(ForbiddenAccessException.class);

        verifyNoInteractions(outboundEventRepository, outboundEventDispatcher, auditLogService);
    }

    @Test
    void sendLiveSteeringPropagatesExternalServiceExceptionWhenDispatchFails() {
        UUID sessionId = UUID.randomUUID();
        UUID outboundRowId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.ACTIVE);
        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(session));
        when(outboundEventRepository.save(any(OutboundEvent.class))).thenAnswer(inv -> {
            OutboundEvent ev = inv.getArgument(0);
            ev.setId(outboundRowId);
            return ev;
        });
        doThrow(new ExternalServiceException("Team 3 unavailable"))
                .when(outboundEventDispatcher)
                .dispatchSteering(eq(outboundRowId), eq(sessionId), eq(1L), any(Team3SteeringRequestDto.class));

        assertThatThrownBy(() -> sessionService.sendLiveSteering(
                sessionId,
                new SessionSteeringRequestDto("הנחיה", null, null)
        )).isInstanceOf(ExternalServiceException.class);
    }

    @Test
    void endSessionOnActiveTransitionsToDrainingWritesOutboxDispatchesAndLogsAudit() {
        UUID sessionId = UUID.randomUUID();
        UUID outboundRowId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.ACTIVE);
        Instant startedAt = Instant.now().minusSeconds(900).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        session.setStartedAt(startedAt);

        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(session));
        when(therapySessionRepository.save(any(TherapySession.class))).thenAnswer(inv -> inv.getArgument(0));
        when(outboundEventRepository.save(any(OutboundEvent.class))).thenAnswer(inv -> {
            OutboundEvent ev = inv.getArgument(0);
            ev.setId(outboundRowId);
            return ev;
        });

        SessionResponseDto response = sessionService.endSession(sessionId);

        assertThat(response.getId()).isEqualTo(sessionId);
        assertThat(response.getStatus()).isEqualTo(SessionStatus.COMPLETED);
        assertThat(session.getArchivePhase()).isEqualTo(ArchivePhase.DRAINING);
        assertThat(session.getEndEventId()).isNotNull();
        assertThat(response.getStartedAt()).isEqualTo(startedAt);
        assertThat(response.getEndedAt()).isNotNull();
        assertThat(response.getEndedAt().getNano() % 1_000_000).isZero();
        assertThat(response.getDurationSeconds()).isGreaterThanOrEqualTo(900L);

        ArgumentCaptor<Team3EndSessionRequestDto> captor = ArgumentCaptor.forClass(Team3EndSessionRequestDto.class);
        verify(outboundEventDispatcher).dispatchEndWithRetry(eq(outboundRowId), eq(sessionId), captor.capture());
        Team3EndSessionRequestDto notified = captor.getValue();
        assertThat(notified.eventId()).isEqualTo(session.getEndEventId());
        assertThat(notified.startedAt()).isEqualTo(startedAt);
        assertThat(notified.endedAt()).isEqualTo(response.getEndedAt());
        assertThat(notified.durationSeconds()).isEqualTo(response.getDurationSeconds());

        verify(auditLogService).logAction(
                therapistId,
                SessionService.ACTION_END_SESSION,
                SessionService.RESOURCE_TYPE_SESSION,
                sessionId.toString()
        );
    }

    @Test
    void endSessionOnCreatedCancelsLocallyWithoutCallingTeam3OrWritingOutbox() {
        UUID sessionId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.CREATED);
        session.setStartedAt(null);

        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(session));
        when(therapySessionRepository.save(any(TherapySession.class))).thenAnswer(inv -> inv.getArgument(0));

        SessionResponseDto response = sessionService.endSession(sessionId);

        assertThat(response.getStatus()).isEqualTo(SessionStatus.COMPLETED);
        assertThat(session.getArchivePhase()).isEqualTo(ArchivePhase.SEALED);
        assertThat(session.getSummaryStatus()).isEqualTo(SummaryStatus.EMPTY);
        assertThat(session.getEndEventId()).isNull();
        assertThat(response.getStartedAt()).isEqualTo(response.getEndedAt());
        assertThat(response.getDurationSeconds()).isZero();
        verify(therapySessionRepository).save(session);
        verifyNoInteractions(outboundEventRepository, outboundEventDispatcher);
        verify(auditLogService).logAction(
                therapistId,
                SessionService.ACTION_END_SESSION,
                SessionService.RESOURCE_TYPE_SESSION,
                sessionId.toString()
        );
    }

    @Test
    void endSessionRejectsAlreadyCompletedSession() {
        UUID sessionId = UUID.randomUUID();
        TherapySession session = buildSession(sessionId, patientId, therapistId, SessionStatus.COMPLETED);
        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(session));

        assertThatThrownBy(() -> sessionService.endSession(sessionId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already completed");

        verify(therapySessionRepository, never()).save(any());
        verifyNoInteractions(outboundEventRepository, outboundEventDispatcher, auditLogService);
    }

    @Test
    void endSessionThrowsForbiddenForOtherTherapist() {
        UUID sessionId = UUID.randomUUID();
        TherapySession otherSession = buildSession(sessionId, patientId, UUID.randomUUID(), SessionStatus.ACTIVE);
        when(therapySessionRepository.findByIdForUpdate(sessionId)).thenReturn(Optional.of(otherSession));

        assertThatThrownBy(() -> sessionService.endSession(sessionId))
                .isInstanceOf(ForbiddenAccessException.class);

        verify(therapySessionRepository, never()).save(any());
        verifyNoInteractions(outboundEventRepository, outboundEventDispatcher, auditLogService);
    }

    private static void authenticateAsTherapist(UUID therapistId) {
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                therapistId,
                null,
                List.of(new SimpleGrantedAuthority(JwtService.ROLE_THERAPIST))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    private static Patient buildPatient(UUID id, UUID therapistId) {
        Patient patient = new Patient();
        patient.setId(id);
        patient.setTherapistId(therapistId);
        patient.setDisplayAlias("נועם");
        patient.setAge(8);
        return patient;
    }

    private static TherapySession buildSession(UUID id, UUID patientId, UUID therapistId, SessionStatus status) {
        TherapySession session = new TherapySession();
        session.setId(id);
        session.setPatientId(patientId);
        session.setTherapistId(therapistId);
        session.setCharacterId("char_astro");
        session.setStatus(status);
        session.setSessionGoals("מטרות מפגש");
        return session;
    }
}
