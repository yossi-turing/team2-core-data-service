package com.therapy.coredataservice.repository;

import com.therapy.coredataservice.entity.TherapySession;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Minimal stub matching AGENT_SYNC_CONTRACT.md Section 4.4 (owned by Issue #5).
 */
@Repository
public interface TherapySessionRepository extends JpaRepository<TherapySession, UUID> {
    List<TherapySession> findAllByPatientIdAndTherapistIdOrderByStartedAtDesc(UUID patientId, UUID therapistId);

    Optional<TherapySession> findByIdAndTherapistId(UUID id, UUID therapistId);

    /**
     * Issue #31 (Contract 5 R2 · LIVE-1): pessimistic row lock used to serialize
     * session-activation / archive transitions against concurrent internal calls.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from TherapySession s where s.id = :id")
    Optional<TherapySession> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Issue #33 (Contract 5 R2 · LIVE-1): finds the latest eligible READY summary from a prior
     * completed and archived session for the same (patientId, therapistId), ordered by endedAt DESC, id DESC.
     */
    @Query("""
            select s from TherapySession s
            where s.patientId = :patientId
              and s.therapistId = :therapistId
              and s.id <> :currentSessionId
              and s.status = com.therapy.coredataservice.entity.SessionStatus.COMPLETED
              and s.transcriptArchived = true
              and s.summaryStatus = com.therapy.coredataservice.entity.SummaryStatus.READY
              and s.summaryReuseApproved = true
              and s.endedAt is not null
              and s.endedAt < :cutoff
            order by s.endedAt desc, s.id desc
            """)
    List<TherapySession> findEligiblePreviousSummaries(
            @Param("patientId") UUID patientId,
            @Param("therapistId") UUID therapistId,
            @Param("currentSessionId") UUID currentSessionId,
            @Param("cutoff") Instant cutoff,
            Pageable pageable
    );
}
