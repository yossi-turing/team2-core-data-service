package com.therapy.coredataservice.repository;

import com.therapy.coredataservice.entity.SessionLiveEntry;
import com.therapy.coredataservice.entity.SpeakerType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): access to the encrypted live Staging entries.
 */
@Repository
public interface SessionLiveEntryRepository extends JpaRepository<SessionLiveEntry, UUID> {

    List<SessionLiveEntry> findBySessionIdOrderBySequenceNumberAsc(UUID sessionId);

    Optional<SessionLiveEntry> findBySessionIdAndSequenceNumber(UUID sessionId, Integer sequenceNumber);

    Optional<SessionLiveEntry> findBySessionIdAndTurnIdAndSpeaker(UUID sessionId, UUID turnId, SpeakerType speaker);

    boolean existsBySessionIdAndSequenceNumber(UUID sessionId, Integer sequenceNumber);

    long countBySessionId(UUID sessionId);
}
