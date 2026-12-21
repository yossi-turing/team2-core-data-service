package com.therapy.coredataservice.service;

import com.therapy.coredataservice.dto.internal.SteeringReceiptDto;
import com.therapy.coredataservice.dto.internal.Team3EndSessionRequestDto;
import com.therapy.coredataservice.dto.internal.Team3SteeringRequestDto;
import com.therapy.coredataservice.entity.OutboundEvent;
import com.therapy.coredataservice.entity.OutboundEventType;
import com.therapy.coredataservice.entity.OutboundStatus;
import com.therapy.coredataservice.exception.ExternalServiceException;
import com.therapy.coredataservice.repository.OutboundEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboundEventDispatcherTest {

    @Mock
    private OutboundEventRepository outboundEventRepository;

    @Mock
    private Team3AiClient team3AiClient;

    private OutboundEventDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = new OutboundEventDispatcher(outboundEventRepository, team3AiClient, 0L);
    }

    @Test
    void dispatchEndRetriesUpToThreeTimesReusingSameEventIdAndSucceedsOnSecondAttempt() {
        UUID eventRowId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID endEventId = UUID.randomUUID();

        OutboundEvent event = new OutboundEvent();
        event.setId(eventRowId);
        event.setSessionId(sessionId);
        event.setEventId(endEventId);
        event.setType(OutboundEventType.END);
        event.setStatus(OutboundStatus.PENDING);

        when(outboundEventRepository.findById(eventRowId)).thenReturn(Optional.of(event));
        when(outboundEventRepository.save(any(OutboundEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new ExternalServiceException("temporary failure"))
                .doNothing()
                .when(team3AiClient).notifySessionEnded(eq(sessionId), any(Team3EndSessionRequestDto.class));

        Team3EndSessionRequestDto payload = new Team3EndSessionRequestDto(
                endEventId, Instant.parse("2026-12-01T10:00:00Z"), Instant.parse("2026-12-01T10:15:00Z"), 900L);

        dispatcher.dispatchEndWithRetry(eventRowId, sessionId, payload);

        ArgumentCaptor<Team3EndSessionRequestDto> captor = ArgumentCaptor.forClass(Team3EndSessionRequestDto.class);
        verify(team3AiClient, times(2)).notifySessionEnded(eq(sessionId), captor.capture());
        List<Team3EndSessionRequestDto> sent = captor.getAllValues();
        assertThat(sent).extracting(Team3EndSessionRequestDto::eventId).containsOnly(endEventId);
        assertThat(event.getAttempts()).isEqualTo(2);
        assertThat(event.getStatus()).isEqualTo(OutboundStatus.SENT);
        assertThat(event.getLastAttemptAt()).isNotNull();
    }

    @Test
    void dispatchEndMarksFailedAfterThreeFailedAttemptsWithoutThrowing() {
        UUID eventRowId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID endEventId = UUID.randomUUID();

        OutboundEvent event = new OutboundEvent();
        event.setId(eventRowId);
        event.setSessionId(sessionId);
        event.setEventId(endEventId);
        event.setType(OutboundEventType.END);
        event.setStatus(OutboundStatus.PENDING);

        when(outboundEventRepository.findById(eventRowId)).thenReturn(Optional.of(event));
        when(outboundEventRepository.save(any(OutboundEvent.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new ExternalServiceException("Team 3 unreachable"))
                .when(team3AiClient).notifySessionEnded(eq(sessionId), any(Team3EndSessionRequestDto.class));

        Team3EndSessionRequestDto payload = new Team3EndSessionRequestDto(
                endEventId, Instant.parse("2026-12-01T10:00:00Z"), Instant.parse("2026-12-01T10:15:00Z"), 900L);

        dispatcher.dispatchEndWithRetry(eventRowId, sessionId, payload);

        verify(team3AiClient, times(3)).notifySessionEnded(eq(sessionId), eq(payload));
        assertThat(event.getAttempts()).isEqualTo(3);
        assertThat(event.getStatus()).isEqualTo(OutboundStatus.FAILED);
    }

    @Test
    void dispatchSteeringMarksSentOnValidReceiptAndFailedOnException() {
        UUID eventRowId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        OutboundEvent event = new OutboundEvent();
        event.setId(eventRowId);

        when(outboundEventRepository.findById(eventRowId)).thenReturn(Optional.of(event));
        when(outboundEventRepository.save(any(OutboundEvent.class))).thenAnswer(inv -> inv.getArgument(0));

        Team3SteeringRequestDto payload = new Team3SteeringRequestDto(
                eventId, "הנחיה", "calm", "talk_calm", Instant.parse("2026-12-01T10:05:00Z"));
        when(team3AiClient.forwardSteering(sessionId, 1L, payload))
                .thenReturn(new SteeringReceiptDto("QUEUED", eventId, 1L));

        SteeringReceiptDto receipt = dispatcher.dispatchSteering(eventRowId, sessionId, 1L, payload);
        assertThat(receipt.status()).isEqualTo("QUEUED");
        assertThat(event.getStatus()).isEqualTo(OutboundStatus.SENT);
        assertThat(event.getAttempts()).isEqualTo(1);

        doThrow(new ExternalServiceException("Team 3 error"))
                .when(team3AiClient).forwardSteering(sessionId, 2L, payload);

        assertThatThrownBy(() -> dispatcher.dispatchSteering(eventRowId, sessionId, 2L, payload))
                .isInstanceOf(ExternalServiceException.class);
        assertThat(event.getStatus()).isEqualTo(OutboundStatus.FAILED);
    }
}
