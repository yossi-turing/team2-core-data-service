package com.therapy.coredataservice.repository;

import com.therapy.coredataservice.entity.OutboundEvent;
import com.therapy.coredataservice.entity.OutboundStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): access to the encrypted Outbox events.
 */
@Repository
public interface OutboundEventRepository extends JpaRepository<OutboundEvent, UUID> {

    List<OutboundEvent> findByStatusOrderByCreatedAtAsc(OutboundStatus status);

    List<OutboundEvent> findBySessionIdOrderByCreatedAtAsc(UUID sessionId);

    Optional<OutboundEvent> findBySessionIdAndEventId(UUID sessionId, UUID eventId);
}
