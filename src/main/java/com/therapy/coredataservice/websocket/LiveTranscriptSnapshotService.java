package com.therapy.coredataservice.websocket;

import com.therapy.coredataservice.dto.session.TranscriptEntryDto;
import com.therapy.coredataservice.entity.SessionLiveEntry;
import com.therapy.coredataservice.entity.SessionStatus;
import com.therapy.coredataservice.entity.TherapySession;
import com.therapy.coredataservice.repository.SessionLiveEntryRepository;
import com.therapy.coredataservice.repository.TherapySessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Transactional read helper for Contract 1.5 WebSocket authentication.
 * Verifies therapist ownership (tenant isolation) and loads the ordered initial transcript snapshot
 * from either the permanent archive or the live staging table.
 */
@Service
public class LiveTranscriptSnapshotService {

    private final TherapySessionRepository therapySessionRepository;
    private final SessionLiveEntryRepository sessionLiveEntryRepository;

    public LiveTranscriptSnapshotService(
            TherapySessionRepository therapySessionRepository,
            SessionLiveEntryRepository sessionLiveEntryRepository
    ) {
        this.therapySessionRepository = therapySessionRepository;
        this.sessionLiveEntryRepository = sessionLiveEntryRepository;
    }

    public record SessionSnapshot(List<TranscriptEntryDto> entries, boolean completed) {
    }

    @Transactional(readOnly = true)
    public Optional<SessionSnapshot> loadOwnedSnapshot(UUID sessionId, UUID therapistId) {
        Optional<TherapySession> ownedSession = therapySessionRepository.findByIdAndTherapistId(sessionId, therapistId);
        if (ownedSession.isEmpty()) {
            return Optional.empty();
        }

        TherapySession session = ownedSession.get();
        List<TranscriptEntryDto> entries;

        if (session.isTranscriptArchived() || (session.getTranscript() != null && !session.getTranscript().isEmpty())) {
            entries = session.getTranscript().stream()
                    .sorted(Comparator.comparing(e -> e.getSequenceNumber() == null ? Integer.MAX_VALUE : e.getSequenceNumber()))
                    .map(TranscriptEntryDto::from)
                    .toList();
        } else {
            entries = sessionLiveEntryRepository.findBySessionIdOrderBySequenceNumberAsc(sessionId).stream()
                    .map(LiveTranscriptSnapshotService::fromLiveEntry)
                    .toList();
        }

        boolean completed = session.getStatus() == SessionStatus.COMPLETED;
        return Optional.of(new SessionSnapshot(entries, completed));
    }

    public static TranscriptEntryDto fromLiveEntry(SessionLiveEntry entry) {
        return new TranscriptEntryDto(
                entry.getSequenceNumber(),
                Instant.ofEpochMilli(entry.getTimestampMillis()),
                entry.getSpeaker(),
                entry.getContent(),
                entry.getTtsDirectives(),
                entry.getAnimationTriggerId()
        );
    }
}
