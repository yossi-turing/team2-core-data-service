package com.therapy.coredataservice.service;

import com.therapy.coredataservice.dto.internal.SteeringReceiptDto;
import com.therapy.coredataservice.dto.internal.Team3EndSessionRequestDto;
import com.therapy.coredataservice.dto.internal.Team3SteeringRequestDto;
import com.therapy.coredataservice.entity.OutboundStatus;
import com.therapy.coredataservice.exception.ExternalServiceException;
import com.therapy.coredataservice.repository.OutboundEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Dispatches persisted {@code OutboundEvent} rows to Team 3 AFTER database commit
 * (Transactional Outbox pattern), updating delivery status and attempt counts in
 * isolated {@code REQUIRES_NEW} transactions.
 */
@Service
public class OutboundEventDispatcher {

    public static final int MAX_END_ATTEMPTS = 3;

    private static final Logger log = LoggerFactory.getLogger(OutboundEventDispatcher.class);

    private final OutboundEventRepository outboundEventRepository;
    private final Team3AiClient team3AiClient;
    private final TransactionTemplate requiresNewTx;
    private final long endRetryBackoffMs;

    @Autowired
    public OutboundEventDispatcher(
            OutboundEventRepository outboundEventRepository,
            Team3AiClient team3AiClient,
            PlatformTransactionManager transactionManager,
            @Value("${app.integrations.team3.end-retry-backoff-ms:100}") long endRetryBackoffMs
    ) {
        this.outboundEventRepository = outboundEventRepository;
        this.team3AiClient = team3AiClient;
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiresNewTx = template;
        this.endRetryBackoffMs = Math.max(0L, endRetryBackoffMs);
    }

    OutboundEventDispatcher(
            OutboundEventRepository outboundEventRepository,
            Team3AiClient team3AiClient,
            long endRetryBackoffMs
    ) {
        this.outboundEventRepository = outboundEventRepository;
        this.team3AiClient = team3AiClient;
        this.requiresNewTx = null;
        this.endRetryBackoffMs = Math.max(0L, endRetryBackoffMs);
    }

    public SteeringReceiptDto dispatchSteering(
            UUID outboundEventId,
            UUID sessionId,
            long steeringRevision,
            Team3SteeringRequestDto payload
    ) {
        Instant attemptTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        try {
            SteeringReceiptDto receipt = team3AiClient.forwardSteering(sessionId, steeringRevision, payload);
            updateEventStatus(outboundEventId, 1, attemptTime, OutboundStatus.SENT);
            return receipt;
        } catch (ExternalServiceException ex) {
            updateEventStatus(outboundEventId, 1, attemptTime, OutboundStatus.FAILED);
            throw ex;
        }
    }

    /**
     * Dispatches the outbound {@code /end} notification to Team 3 with up to 3 attempts
     * reusing the exact same {@code eventId}. Never throws back to the therapist caller
     * because the session is already safely committed as {@code COMPLETED / DRAINING}.
     */
    public void dispatchEndWithRetry(
            UUID outboundEventId,
            UUID sessionId,
            Team3EndSessionRequestDto payload
    ) {
        ExternalServiceException lastException = null;
        for (int attempt = 1; attempt <= MAX_END_ATTEMPTS; attempt++) {
            Instant attemptTime = Instant.now().truncatedTo(ChronoUnit.MILLIS);
            try {
                team3AiClient.notifySessionEnded(sessionId, payload);
                updateEventStatus(outboundEventId, attempt, attemptTime, OutboundStatus.SENT);
                return;
            } catch (ExternalServiceException ex) {
                lastException = ex;
                OutboundStatus status = (attempt < MAX_END_ATTEMPTS)
                        ? OutboundStatus.PENDING
                        : OutboundStatus.FAILED;
                updateEventStatus(outboundEventId, attempt, attemptTime, status);
                log.warn("Attempt {}/{} to notify Team 3 about ending session {} (eventId={}) failed: {}",
                        attempt, MAX_END_ATTEMPTS, sessionId, payload.eventId(), ex.getMessage());
                if (attempt < MAX_END_ATTEMPTS && endRetryBackoffMs > 0) {
                    sleepQuietly(endRetryBackoffMs);
                }
            }
        }
        log.error("Session {} was marked COMPLETED/DRAINING in DB, but outbound Team 3 end notification (eventId={}) failed after {} attempts.",
                sessionId, payload.eventId(), MAX_END_ATTEMPTS, lastException);
    }

    private void updateEventStatus(UUID outboundEventId, int attempts, Instant attemptTime, OutboundStatus status) {
        if (outboundEventId == null) {
            return;
        }
        Runnable updater = () -> outboundEventRepository.findById(outboundEventId).ifPresent(event -> {
            event.setAttempts(attempts);
            event.setLastAttemptAt(attemptTime);
            event.setStatus(status);
            outboundEventRepository.save(event);
        });
        if (requiresNewTx != null) {
            requiresNewTx.executeWithoutResult(tx -> updater.run());
        } else {
            updater.run();
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
