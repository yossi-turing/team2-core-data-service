package com.therapy.coredataservice.service;

import com.therapy.coredataservice.dto.internal.SteeringReceiptDto;
import com.therapy.coredataservice.dto.internal.Team3EndSessionRequestDto;
import com.therapy.coredataservice.dto.internal.Team3SteeringRequestDto;
import com.therapy.coredataservice.exception.ExternalServiceException;
import com.therapy.coredataservice.security.InternalApiKeyFilter;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class Team3AiClientTest {

    private static final String BASE_URL = "https://team3-ai.example.com/";
    private static final String API_KEY = "team3-secret-key";

    @Test
    void forwardSteeringPostsContract531PayloadWithRevisionHeaderAndValidatesReceipt() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        Team3AiClient client = new Team3AiClient(builder.build(), BASE_URL, API_KEY);

        UUID sessionId = UUID.fromString("77a1b2c3-4567-89ab-cdef-0123456789ab");
        UUID eventId = UUID.fromString("550e8400-e29b-41d4-a716-446655440001");
        Instant issuedAt = Instant.parse("2026-11-25T20:00:00Z");

        server.expect(requestTo("https://team3-ai.example.com/internal/api/v1/sessions/" + sessionId + "/steering"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(InternalApiKeyFilter.HEADER_NAME, API_KEY))
                .andExpect(header(Team3AiClient.HEADER_STEERING_REVISION, "4"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.instruction").value("לעודד את הילד לדבר על הרגשות שלו"))
                .andExpect(jsonPath("$.desiredTone").value("calm"))
                .andExpect(jsonPath("$.suggestedAnimationTriggerId").value("talk_calm"))
                .andExpect(jsonPath("$.issuedAt").value("2026-11-25T20:00:00Z"))
                .andRespond(withSuccess("{\"status\":\"QUEUED\",\"eventId\":\"" + eventId + "\",\"revision\":4}",
                        MediaType.APPLICATION_JSON));

        SteeringReceiptDto receipt = client.forwardSteering(sessionId, 4L, new Team3SteeringRequestDto(
                eventId,
                "לעודד את הילד לדבר על הרגשות שלו",
                "calm",
                "talk_calm",
                issuedAt
        ));

        assertThat(receipt.status()).isEqualTo("QUEUED");
        assertThat(receipt.revision()).isEqualTo(4L);
        server.verify();
    }

    @Test
    void forwardSteeringAcceptsStaleAndDuplicateReceiptsAndRejectsUnknownStatus() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        Team3AiClient client = new Team3AiClient(builder.build(), BASE_URL, API_KEY);

        UUID sessionId = UUID.randomUUID();
        Team3SteeringRequestDto payload = new Team3SteeringRequestDto(
                UUID.randomUUID(), "הנחיה", null, null, Instant.parse("2026-11-25T20:00:00Z"));

        server.expect(requestTo("https://team3-ai.example.com/internal/api/v1/sessions/" + sessionId + "/steering"))
                .andRespond(withSuccess("{\"status\":\"STALE\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://team3-ai.example.com/internal/api/v1/sessions/" + sessionId + "/steering"))
                .andRespond(withSuccess("{\"status\":\"DUPLICATE\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://team3-ai.example.com/internal/api/v1/sessions/" + sessionId + "/steering"))
                .andRespond(withSuccess("{\"status\":\"UNKNOWN_STATUS\"}", MediaType.APPLICATION_JSON));

        assertThat(client.forwardSteering(sessionId, 2L, payload).status()).isEqualTo("STALE");
        assertThat(client.forwardSteering(sessionId, 2L, payload).status()).isEqualTo("DUPLICATE");
        assertThatThrownBy(() -> client.forwardSteering(sessionId, 3L, payload))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("Invalid SteeringReceipt");

        server.verify();
    }

    @Test
    void notifySessionEndedPostsContract532PayloadAndAccepts202() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        Team3AiClient client = new Team3AiClient(builder.build(), BASE_URL, API_KEY);

        UUID sessionId = UUID.fromString("77a1b2c3-4567-89ab-cdef-0123456789ab");
        UUID eventId = UUID.fromString("550e8400-e29b-41d4-a716-446655440002");
        Instant startedAt = Instant.parse("2026-11-25T19:30:00Z");
        Instant endedAt = Instant.parse("2026-11-25T20:00:00Z");

        server.expect(requestTo("https://team3-ai.example.com/internal/api/v1/sessions/" + sessionId + "/end"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(InternalApiKeyFilter.HEADER_NAME, API_KEY))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.startedAt").value("2026-11-25T19:30:00Z"))
                .andExpect(jsonPath("$.endedAt").value("2026-11-25T20:00:00Z"))
                .andExpect(jsonPath("$.durationSeconds").value(1800))
                .andRespond(withStatus(HttpStatus.ACCEPTED));

        client.notifySessionEnded(sessionId, new Team3EndSessionRequestDto(
                eventId,
                startedAt,
                endedAt,
                1800L
        ));

        server.verify();
    }

    @Test
    void forwardSteeringThrowsExternalServiceExceptionWhenTeam3ReturnsServerError() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        Team3AiClient client = new Team3AiClient(builder.build(), BASE_URL, API_KEY);

        UUID sessionId = UUID.randomUUID();
        server.expect(requestTo("https://team3-ai.example.com/internal/api/v1/sessions/" + sessionId + "/steering"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.forwardSteering(sessionId, 1L, new Team3SteeringRequestDto(
                UUID.randomUUID(), "הנחיה", null, null, Instant.now()
        )))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining(sessionId.toString());

        server.verify();
    }

    @Test
    void notifySessionEndedThrowsExternalServiceExceptionWhenApiKeyMissing() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        Team3AiClient client = new Team3AiClient(builder.build(), BASE_URL, "   ");

        UUID sessionId = UUID.randomUUID();
        assertThatThrownBy(() -> client.notifySessionEnded(sessionId, new Team3EndSessionRequestDto(
                UUID.randomUUID(), Instant.now(), Instant.now(), 0L
        )))
                .isInstanceOf(ExternalServiceException.class)
                .hasMessageContaining("TEAM3_INTERNAL_API_KEY");

        server.verify();
    }

    @Test
    void outboundCallsSkipGracefullyWhenBaseUrlIsBlank() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        Team3AiClient client = new Team3AiClient(builder.build(), "", "");

        UUID sessionId = UUID.randomUUID();
        assertThatCode(() -> {
            SteeringReceiptDto receipt = client.forwardSteering(sessionId, 1L, new Team3SteeringRequestDto(
                    UUID.randomUUID(), "הנחיה", null, null, Instant.now()
            ));
            assertThat(receipt.status()).isEqualTo("QUEUED");
            client.notifySessionEnded(sessionId, new Team3EndSessionRequestDto(
                    UUID.randomUUID(), Instant.now(), Instant.now(), 0L
            ));
        }).doesNotThrowAnyException();

        server.verify();
    }
}
