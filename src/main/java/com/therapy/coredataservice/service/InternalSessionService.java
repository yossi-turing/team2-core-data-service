package com.therapy.coredataservice.service;

import com.therapy.coredataservice.dto.internal.LiveEntryReceiptDto;
import com.therapy.coredataservice.dto.internal.LiveEntryRequestDto;
import com.therapy.coredataservice.dto.internal.PreviousSummaryResponseDto;
import com.therapy.coredataservice.dto.internal.SessionAiContextResponseDto;
import com.therapy.coredataservice.dto.internal.SessionAiContextResponseDto.AnimationContextDto;
import com.therapy.coredataservice.dto.internal.SessionAiContextResponseDto.CharacterContextDto;
import com.therapy.coredataservice.dto.internal.SessionAiContextResponseDto.PatientContextDto;
import com.therapy.coredataservice.dto.internal.SessionAiContextResponseDto.SessionDirectivesDto;
import com.therapy.coredataservice.dto.internal.SessionCompleteRequestDto;
import com.therapy.coredataservice.dto.internal.SessionCompleteResponseDto;
import com.therapy.coredataservice.dto.internal.SessionSummaryPutRequestDto;
import com.therapy.coredataservice.dto.internal.SessionSummaryReceiptDto;
import com.therapy.coredataservice.entity.ArchivePhase;
import com.therapy.coredataservice.entity.CharacterEntity;
import com.therapy.coredataservice.entity.Patient;
import com.therapy.coredataservice.entity.SessionLiveEntry;
import com.therapy.coredataservice.entity.SessionProfile;
import com.therapy.coredataservice.entity.SessionStatus;
import com.therapy.coredataservice.entity.SpeakerType;
import com.therapy.coredataservice.entity.SummaryStatus;
import com.therapy.coredataservice.entity.TherapySession;
import com.therapy.coredataservice.entity.TranscriptEntry;
import com.therapy.coredataservice.exception.ConflictException;
import com.therapy.coredataservice.exception.ProblemCode;
import com.therapy.coredataservice.exception.ProblemException;
import com.therapy.coredataservice.exception.ResourceNotFoundException;
import com.therapy.coredataservice.dto.session.TranscriptEntryDto;
import com.therapy.coredataservice.repository.CharacterRepository;
import com.therapy.coredataservice.repository.PatientRepository;
import com.therapy.coredataservice.repository.SessionLiveEntryRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import com.therapy.coredataservice.websocket.LiveTranscriptBroadcaster;
import com.therapy.coredataservice.websocket.LiveTranscriptSnapshotService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Business logic for Contract 5 (Internal API for Team 3 AI Engine & Team 5 Real-Time Orchestrator),
 * supporting both Contract 5 R2 · LIVE-1 and legacy v1 backward compatibility.
 */
@Service
public class InternalSessionService {

    public static final int MAX_TRANSCRIPT_ENTRIES = 500;
    public static final int MAX_COMPLETE_PAYLOAD_BYTES = 2_000_000;
    public static final int MAX_LIVE_ENTRY_CONTENT_LENGTH = 10_000;
    public static final int MAX_TTS_DIRECTIVES_LENGTH = 255;
    public static final int MAX_ANIMATION_TRIGGER_ID_LENGTH = 100;
    public static final int MAX_SUMMARY_CODE_POINTS = 2_000;
    private static final Pattern SHA256_HEX_PATTERN = Pattern.compile("^[0-9a-f]{64}$");

    private final TherapySessionRepository therapySessionRepository;
    private final PatientRepository patientRepository;
    private final CharacterRepository characterRepository;
    private final SessionLiveEntryRepository sessionLiveEntryRepository;
    private final LiveTranscriptBroadcaster liveTranscriptBroadcaster;

    public InternalSessionService(
            TherapySessionRepository therapySessionRepository,
            PatientRepository patientRepository,
            CharacterRepository characterRepository,
            SessionLiveEntryRepository sessionLiveEntryRepository
    ) {
        this(
                therapySessionRepository,
                patientRepository,
                characterRepository,
                sessionLiveEntryRepository,
                null
        );
    }

    @Autowired
    public InternalSessionService(
            TherapySessionRepository therapySessionRepository,
            PatientRepository patientRepository,
            CharacterRepository characterRepository,
            SessionLiveEntryRepository sessionLiveEntryRepository,
            LiveTranscriptBroadcaster liveTranscriptBroadcaster
    ) {
        this.therapySessionRepository = therapySessionRepository;
        this.patientRepository = patientRepository;
        this.characterRepository = characterRepository;
        this.sessionLiveEntryRepository = sessionLiveEntryRepository;
        this.liveTranscriptBroadcaster = liveTranscriptBroadcaster;
    }

    public record CompleteArchiveResult(
            SessionCompleteResponseDto response,
            String archiveSha256,
            UUID endEventId
    ) {
    }

    @Transactional
    public SessionAiContextResponseDto getSessionAiContext(UUID sessionId) {
        TherapySession session = therapySessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Therapy session not found: " + sessionId));

        if (session.getStatus() == SessionStatus.COMPLETED) {
            throw new IllegalArgumentException("Cannot fetch active AI context for an already completed session: " + sessionId);
        }

        Patient patient = patientRepository.findById(session.getPatientId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient not found: " + session.getPatientId()));

        CharacterEntity character = characterRepository.findById(session.getCharacterId())
                .orElseThrow(() -> new ResourceNotFoundException("Character not found: " + session.getCharacterId()));

        TherapySession activeSession = session;
        if (session.getStatus() == SessionStatus.CREATED) {
            session.setStatus(SessionStatus.ACTIVE);
            if (session.getStartedAt() == null) {
                session.setStartedAt(nowUtcMillis());
            }
            activeSession = therapySessionRepository.save(session);
        }

        return mapToAiContextResponse(activeSession, patient, character);
    }

    /**
     * Contract 5 R2 · LIVE-1 (Action 2): fetches the latest eligible READY summary from a prior
     * completed and archived session for the same (patientId, therapistId), or explicit null.
     */
    @Transactional(readOnly = true)
    public PreviousSummaryResponseDto getPreviousSummary(UUID sessionId) {
        TherapySession current = therapySessionRepository.findById(sessionId)
                .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));

        Instant cutoff = current.getStartedAt() != null ? current.getStartedAt() : nowUtcMillis();

        List<TherapySession> candidates = therapySessionRepository.findEligiblePreviousSummaries(
                current.getPatientId(),
                current.getTherapistId(),
                current.getId(),
                cutoff,
                PageRequest.of(0, 1)
        );

        String summary = candidates.isEmpty() ? null : candidates.get(0).getAiSummary();
        return new PreviousSummaryResponseDto(sessionId, summary);
    }

    /**
     * Contract 5 R2 · LIVE-1 (Action 4): stages one encrypted finalized utterance in strict sequence order
     * (odd = CHILD, even = CHARACTER) under a pessimistic lock on the session row.
     */
    @Transactional
    public LiveEntryReceiptDto stageLiveEntry(UUID sessionId, int sequenceNumber, LiveEntryRequestDto request) {
        validateLiveEntryInput(sequenceNumber, request);

        TherapySession session = therapySessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));

        if (session.getArchivePhase() == ArchivePhase.SEALED || session.isTranscriptArchived()) {
            throw new ProblemException(ProblemCode.CLOSED);
        }
        if (session.getStatus() == SessionStatus.CREATED) {
            throw new ProblemException(ProblemCode.NOT_ACTIVE);
        }

        long timestampMillis = request.timestamp().truncatedTo(ChronoUnit.MILLIS).toEpochMilli();

        Optional<SessionLiveEntry> existingBySeq =
                sessionLiveEntryRepository.findBySessionIdAndSequenceNumber(sessionId, sequenceNumber);
        if (existingBySeq.isPresent()) {
            SessionLiveEntry existing = existingBySeq.get();
            if (isSameLiveEntry(existing, request, timestampMillis)) {
                return new LiveEntryReceiptDto(sessionId, sequenceNumber, existing.getTurnId());
            }
            throw new ProblemException(ProblemCode.CONFLICT);
        }

        Optional<SessionLiveEntry> existingByTurn =
                sessionLiveEntryRepository.findBySessionIdAndTurnIdAndSpeaker(sessionId, request.turnId(), request.speaker());
        if (existingByTurn.isPresent()) {
            throw new ProblemException(ProblemCode.CONFLICT);
        }

        long currentCount = sessionLiveEntryRepository.countBySessionId(sessionId);
        int expectedSequence = (int) currentCount + 1;

        if (sequenceNumber > MAX_TRANSCRIPT_ENTRIES || expectedSequence > MAX_TRANSCRIPT_ENTRIES) {
            throw new ProblemException(ProblemCode.INVALID);
        }
        if (sequenceNumber != expectedSequence) {
            throw ProblemException.gap(expectedSequence);
        }

        SessionLiveEntry entry = new SessionLiveEntry();
        entry.setSessionId(sessionId);
        entry.setTurnId(request.turnId());
        entry.setSequenceNumber(sequenceNumber);
        entry.setTimestampMillis(timestampMillis);
        entry.setSpeaker(request.speaker());
        entry.setContent(request.content());
        entry.setTtsDirectives(request.ttsDirectives());
        entry.setAnimationTriggerId(request.animationTriggerId());
        entry.setOutcome(request.outcome());

        sessionLiveEntryRepository.save(entry);
        TranscriptEntryDto entryDto = LiveTranscriptSnapshotService.fromLiveEntry(entry);
        runAfterCommit(() -> broadcastTranscriptEntryIfConfigured(sessionId, entryDto));
        return new LiveEntryReceiptDto(sessionId, sequenceNumber, request.turnId());
    }

    /**
     * Legacy-compatible delegate returning only the response body.
     */
    @Transactional
    public SessionCompleteResponseDto completeSession(UUID sessionId, SessionCompleteRequestDto request) {
        return completeSessionWithMetadata(sessionId, request).response();
    }

    /**
     * Contract 5.2 / Contract 5 R2 · LIVE-1 (Action 6) – archives the transcript under a pessimistic lock,
     * marks the session COMPLETED / SEALED, and returns archive metadata headers.
     */
    @Transactional
    public CompleteArchiveResult completeSessionWithMetadata(UUID sessionId, SessionCompleteRequestDto request) {
        if (request.transcript().size() > MAX_TRANSCRIPT_ENTRIES) {
            throw new ProblemException(ProblemCode.INVALID);
        }

        TherapySession session = therapySessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("Therapy session not found: " + sessionId));

        List<SessionLiveEntry> stagedEntries =
                sessionLiveEntryRepository.findBySessionIdOrderBySequenceNumberAsc(sessionId);

        boolean live1Flow = session.getSessionProfile() == SessionProfile.LIVE_1
                && (session.getArchivePhase() != ArchivePhase.OPEN
                || session.getEndEventId() != null
                || !stagedEntries.isEmpty());

        Instant normalizedStart = request.startedAt().truncatedTo(ChronoUnit.MILLIS);
        Instant normalizedEnd = request.endedAt().truncatedTo(ChronoUnit.MILLIS);

        if (normalizedEnd.isBefore(normalizedStart)) {
            if (live1Flow) {
                throw new ProblemException(ProblemCode.INVALID);
            }
            throw new IllegalArgumentException("endedAt cannot be before startedAt");
        }

        String payloadHash = computePayloadHash(request);

        if (session.isTranscriptArchived()) {
            if (payloadHash.equals(session.getTranscriptPayloadHash())) {
                return new CompleteArchiveResult(
                        new SessionCompleteResponseDto(
                                session.getId(),
                                session.getStatus(),
                                session.getTranscript().size()
                        ),
                        session.getTranscriptPayloadHash(),
                        session.getEndEventId()
                );
            }
            if (live1Flow) {
                throw new ProblemException(ProblemCode.CONFLICT);
            }
            throw new ConflictException("A different transcript was already archived for session: " + sessionId);
        }

        // Legacy safety net: a session completed with a stored transcript before the archive flag existed
        // cannot be verified against the new payload, so it must not be overwritten.
        if (session.getStatus() == SessionStatus.COMPLETED && !session.getTranscript().isEmpty()) {
            throw new ConflictException("Transcript already stored for completed session: " + sessionId);
        }

        List<SessionCompleteRequestDto.TranscriptEntryItemDto> sortedItems = request.transcript().stream()
                .sorted(Comparator.comparing(SessionCompleteRequestDto.TranscriptEntryItemDto::sequenceNumber))
                .toList();

        if (live1Flow) {
            validateLive1Archive(session, request, normalizedStart, normalizedEnd, sortedItems, stagedEntries);
        }

        List<TranscriptEntry> transcriptEntries = sortedItems.stream()
                .map(this::toTranscriptEntry)
                .toList();

        if (!live1Flow) {
            session.setSessionProfile(SessionProfile.LEGACY);
        }
        session.setStartedAt(normalizedStart);
        session.setEndedAt(normalizedEnd);
        session.setDurationSeconds(request.durationSeconds());
        session.setAiSummary(request.aiSummary());
        session.setStatus(SessionStatus.COMPLETED);
        session.setArchivePhase(ArchivePhase.SEALED);
        session.setTranscript(transcriptEntries);
        session.setTranscriptArchived(true);
        session.setTranscriptPayloadHash(payloadHash);

        TherapySession savedSession = therapySessionRepository.save(session);
        runAfterCommit(() -> broadcastSessionEndedIfConfigured(sessionId));

        return new CompleteArchiveResult(
                new SessionCompleteResponseDto(
                        savedSession.getId(),
                        savedSession.getStatus(),
                        transcriptEntries.size()
                ),
                payloadHash,
                savedSession.getEndEventId()
        );
    }

    /**
     * Contract 5 R2 · LIVE-1 (Action 7): stores an immutable READY (encrypted, <= 2000 code points)
     * or EMPTY summary bound to (endEventId, lastSequenceNumber, archiveSha256) without modifying
     * {@code transcriptPayloadHash}.
     */
    @Transactional
    public SessionSummaryReceiptDto putSessionSummary(UUID sessionId, SessionSummaryPutRequestDto request) {
        validateSummaryInput(request);

        TherapySession session = therapySessionRepository.findByIdForUpdate(sessionId)
                .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));

        if (!session.isTranscriptArchived() || session.getArchivePhase() != ArchivePhase.SEALED) {
            throw new ProblemException(ProblemCode.ARCHIVE_PENDING);
        }

        int archivedLastSequence = session.getTranscript().size();
        if (!Objects.equals(session.getEndEventId(), request.endEventId())
                || archivedLastSequence != request.lastSequenceNumber()
                || !Objects.equals(session.getTranscriptPayloadHash(), request.archiveSha256())) {
            throw new ProblemException(ProblemCode.CONFLICT);
        }

        if (session.getSummaryStatus() != SummaryStatus.PENDING) {
            boolean identical = session.getSummaryStatus() == request.status()
                    && Objects.equals(session.getAiSummary(), request.aiSummary())
                    && Objects.equals(session.getSummaryLastSequence(), request.lastSequenceNumber());
            if (identical) {
                return new SessionSummaryReceiptDto(
                        sessionId,
                        request.endEventId(),
                        request.lastSequenceNumber(),
                        session.getSummaryStatus()
                );
            }
            throw new ProblemException(ProblemCode.CONFLICT);
        }

        session.setSummaryStatus(request.status());
        session.setAiSummary(request.status() == SummaryStatus.READY ? request.aiSummary() : null);
        session.setSummaryLastSequence(request.lastSequenceNumber());
        therapySessionRepository.save(session);

        return new SessionSummaryReceiptDto(
                sessionId,
                request.endEventId(),
                request.lastSequenceNumber(),
                request.status()
        );
    }

    /**
     * Deterministic SHA-256 (hex) of the /complete payload. Entries are sorted by sequenceNumber,
     * timestamps are truncated to UTC milliseconds, and every value is length-prefixed so the same
     * logical transcript always yields the same hash.
     */
    static String computePayloadHash(SessionCompleteRequestDto request) {
        StringBuilder canonical = new StringBuilder();
        appendField(canonical, formatMillis(request.startedAt()));
        appendField(canonical, formatMillis(request.endedAt()));
        appendField(canonical, String.valueOf(request.durationSeconds()));
        appendField(canonical, request.aiSummary());

        request.transcript().stream()
                .sorted(Comparator.comparing(SessionCompleteRequestDto.TranscriptEntryItemDto::sequenceNumber))
                .forEach(item -> {
                    appendField(canonical, String.valueOf(item.sequenceNumber()));
                    appendField(canonical, formatMillis(item.timestamp()));
                    appendField(canonical, item.speaker() == null ? null : item.speaker().name());
                    appendField(canonical, item.content());
                    appendField(canonical, item.ttsDirectives());
                    appendField(canonical, item.animationTriggerId());
                });

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private void validateLiveEntryInput(int sequenceNumber, LiveEntryRequestDto request) {
        if (sequenceNumber < 1 || request == null) {
            throw new ProblemException(ProblemCode.INVALID);
        }
        if (request.turnId() == null || request.timestamp() == null || request.speaker() == null) {
            throw new ProblemException(ProblemCode.INVALID);
        }
        if (request.content() == null || request.content().isBlank()
                || request.content().length() > MAX_LIVE_ENTRY_CONTENT_LENGTH) {
            throw new ProblemException(ProblemCode.INVALID);
        }
        if (request.ttsDirectives() != null && request.ttsDirectives().length() > MAX_TTS_DIRECTIVES_LENGTH) {
            throw new ProblemException(ProblemCode.INVALID);
        }
        if (request.animationTriggerId() != null
                && request.animationTriggerId().length() > MAX_ANIMATION_TRIGGER_ID_LENGTH) {
            throw new ProblemException(ProblemCode.INVALID);
        }

        SpeakerType expectedSpeaker = (sequenceNumber % 2 == 1) ? SpeakerType.CHILD : SpeakerType.CHARACTER;
        if (request.speaker() != expectedSpeaker) {
            throw new ProblemException(ProblemCode.INVALID);
        }
        if (request.speaker() == SpeakerType.CHILD && request.outcome() != null) {
            throw new ProblemException(ProblemCode.INVALID);
        }
    }

    private boolean isSameLiveEntry(SessionLiveEntry existing, LiveEntryRequestDto request, long timestampMillis) {
        return Objects.equals(existing.getTurnId(), request.turnId())
                && Objects.equals(existing.getTimestampMillis(), timestampMillis)
                && existing.getSpeaker() == request.speaker()
                && Objects.equals(existing.getContent(), request.content())
                && Objects.equals(existing.getTtsDirectives(), request.ttsDirectives())
                && Objects.equals(existing.getAnimationTriggerId(), request.animationTriggerId())
                && existing.getOutcome() == request.outcome();
    }

    private void validateLive1Archive(
            TherapySession session,
            SessionCompleteRequestDto request,
            Instant normalizedStart,
            Instant normalizedEnd,
            List<SessionCompleteRequestDto.TranscriptEntryItemDto> sortedItems,
            List<SessionLiveEntry> stagedEntries
    ) {
        if (session.getArchivePhase() != ArchivePhase.DRAINING) {
            throw new ProblemException(ProblemCode.CONFLICT);
        }
        if (request.aiSummary() != null) {
            throw new ProblemException(ProblemCode.INVALID);
        }
        if (session.getStartedAt() != null
                && !normalizedStart.equals(session.getStartedAt().truncatedTo(ChronoUnit.MILLIS))) {
            throw new ProblemException(ProblemCode.CONFLICT);
        }
        if (session.getEndedAt() != null
                && !normalizedEnd.equals(session.getEndedAt().truncatedTo(ChronoUnit.MILLIS))) {
            throw new ProblemException(ProblemCode.CONFLICT);
        }
        if (session.getDurationSeconds() != null
                && !Objects.equals(request.durationSeconds(), session.getDurationSeconds())) {
            throw new ProblemException(ProblemCode.CONFLICT);
        }
        if (sortedItems.size() != stagedEntries.size()) {
            throw new ProblemException(ProblemCode.CONFLICT);
        }

        for (int i = 0; i < sortedItems.size(); i++) {
            int expectedSeq = i + 1;
            SessionCompleteRequestDto.TranscriptEntryItemDto item = sortedItems.get(i);
            SessionLiveEntry staged = stagedEntries.get(i);

            if (!Objects.equals(item.sequenceNumber(), expectedSeq)
                    || !Objects.equals(staged.getSequenceNumber(), expectedSeq)) {
                throw new ProblemException(ProblemCode.CONFLICT);
            }
            SpeakerType expectedSpeaker = (expectedSeq % 2 == 1) ? SpeakerType.CHILD : SpeakerType.CHARACTER;
            if (item.speaker() != expectedSpeaker || staged.getSpeaker() != expectedSpeaker) {
                throw new ProblemException(ProblemCode.CONFLICT);
            }
            long itemMillis = item.timestamp().truncatedTo(ChronoUnit.MILLIS).toEpochMilli();
            if (!Objects.equals(itemMillis, staged.getTimestampMillis())
                    || !Objects.equals(item.content(), staged.getContent())
                    || !Objects.equals(item.ttsDirectives(), staged.getTtsDirectives())
                    || !Objects.equals(item.animationTriggerId(), staged.getAnimationTriggerId())) {
                throw new ProblemException(ProblemCode.CONFLICT);
            }
        }
        // Note: if sortedItems.size() is odd, the loop above has already verified that the final entry N
        // is SpeakerType.CHILD and matches the proven staged entry N in session_live_entries.
    }

    private void validateSummaryInput(SessionSummaryPutRequestDto request) {
        if (request == null
                || request.endEventId() == null
                || request.lastSequenceNumber() == null
                || request.lastSequenceNumber() < 0
                || request.archiveSha256() == null
                || !SHA256_HEX_PATTERN.matcher(request.archiveSha256()).matches()
                || request.status() == null
                || request.status() == SummaryStatus.PENDING) {
            throw new ProblemException(ProblemCode.INVALID);
        }

        if (request.status() == SummaryStatus.READY) {
            if (request.aiSummary() == null || request.aiSummary().isBlank()) {
                throw new ProblemException(ProblemCode.INVALID);
            }
            int codePoints = request.aiSummary().codePointCount(0, request.aiSummary().length());
            if (codePoints > MAX_SUMMARY_CODE_POINTS) {
                throw new ProblemException(ProblemCode.INVALID);
            }
        } else if (request.status() == SummaryStatus.EMPTY) {
            if (request.aiSummary() != null) {
                throw new ProblemException(ProblemCode.INVALID);
            }
        }
    }

    private static Instant nowUtcMillis() {
        return Instant.now().truncatedTo(ChronoUnit.MILLIS);
    }

    private static String formatMillis(Instant instant) {
        return instant == null ? null : instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private static void appendField(StringBuilder sb, String value) {
        if (value == null) {
            sb.append("-1:");
        } else {
            sb.append(value.length()).append(':').append(value);
        }
        sb.append('|');
    }

    private SessionAiContextResponseDto mapToAiContextResponse(
            TherapySession session,
            Patient patient,
            CharacterEntity character
    ) {
        List<AnimationContextDto> animations = character.getAvailableAnimations() == null
                ? List.of()
                : character.getAvailableAnimations().stream()
                .map(anim -> new AnimationContextDto(
                        anim.getAnimationTriggerId(),
                        anim.getAiUsageDescription()
                ))
                .toList();

        CharacterContextDto characterContext = new CharacterContextDto(
                character.getId(),
                character.getName(),
                character.getVoiceConfigId(),
                character.getUnityModelAssetId(),
                character.getPersonalityProfilePrompt(),
                animations
        );

        // STRICT PII STRIPPING (Contract 5 / AGENTS.md Rule #3):
        // Never include personalDetails or therapistNotes in AI context.
        PatientContextDto patientContext = new PatientContextDto(
                patient.getDisplayAlias(),
                patient.getAge(),
                patient.getEmotionalBackground(),
                patient.getInterestsAndSafeTopics(),
                patient.getLongTermGoals()
        );

        SessionDirectivesDto sessionDirectives = new SessionDirectivesDto(
                session.getSessionGoals(),
                session.getFocusTopics(),
                session.getSensitiveBoundaries()
        );

        return new SessionAiContextResponseDto(
                session.getId(),
                session.getStatus(),
                characterContext,
                patientContext,
                sessionDirectives
        );
    }

    private TranscriptEntry toTranscriptEntry(SessionCompleteRequestDto.TranscriptEntryItemDto item) {
        TranscriptEntry entry = new TranscriptEntry();
        entry.setSequenceNumber(item.sequenceNumber());
        entry.setTimestamp(item.timestamp().truncatedTo(ChronoUnit.MILLIS));
        entry.setSpeaker(item.speaker());
        entry.setContent(item.content());
        entry.setTtsDirectives(item.ttsDirectives());
        entry.setAnimationTriggerId(item.animationTriggerId());
        return entry;
    }

    private void broadcastTranscriptEntryIfConfigured(UUID sessionId, TranscriptEntryDto entry) {
        if (liveTranscriptBroadcaster != null) {
            liveTranscriptBroadcaster.broadcastTranscriptEntry(sessionId, entry);
        }
    }

    private void broadcastSessionEndedIfConfigured(UUID sessionId) {
        if (liveTranscriptBroadcaster != null) {
            liveTranscriptBroadcaster.broadcastSessionEnded(sessionId);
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
}
