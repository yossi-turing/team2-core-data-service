package com.therapy.coredataservice.service;

import com.therapy.coredataservice.dto.internal.Team3EndSessionRequestDto;
import com.therapy.coredataservice.dto.internal.Team3SteeringRequestDto;
import com.therapy.coredataservice.exception.ExternalServiceException;
import com.therapy.coredataservice.security.InternalApiKeyFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;
import java.util.UUID;

/**
 * Outbound HTTP client for Contract 5.3 notifications from Team 2 to Team 3 (AI Engine):
 * <ul>
 *   <li>{@code POST {AI_SERVICE_BASE_URL}/internal/api/v1/sessions/{sessionId}/steering}</li>
 *   <li>{@code POST {AI_SERVICE_BASE_URL}/internal/api/v1/sessions/{sessionId}/end}</li>
 * </ul>
 * Uses header {@code X-Internal-Service-Key} populated from {@code TEAM3_INTERNAL_API_KEY}.
 */
@Service
public class Team3AiClient {

    private static final Logger log = LoggerFactory.getLogger(Team3AiClient.class);

    private final RestClient restClient;
    private final String baseUrl;
    private final String internalApiKey;

    @Autowired
    public Team3AiClient(
            RestClient.Builder restClientBuilder,
            @Value("${app.integrations.team3.base-url:}") String baseUrl,
            @Value("${app.integrations.team3.internal-api-key:}") String internalApiKey,
            @Value("${app.integrations.team3.connect-timeout-ms:5000}") int connectTimeoutMs,
            @Value("${app.integrations.team3.read-timeout-ms:10000}") int readTimeoutMs
    ) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
        requestFactory.setReadTimeout(Duration.ofMillis(readTimeoutMs));

        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.internalApiKey = internalApiKey == null ? "" : internalApiKey.trim();
        this.restClient = restClientBuilder
                .requestFactory(requestFactory)
                .build();
    }

    Team3AiClient(RestClient restClient, String baseUrl, String internalApiKey) {
        this.restClient = restClient;
        this.baseUrl = normalizeBaseUrl(baseUrl);
        this.internalApiKey = internalApiKey == null ? "" : internalApiKey.trim();
    }

    public void forwardSteering(UUID sessionId, Team3SteeringRequestDto payload) {
        if (baseUrl.isEmpty()) {
            log.warn("AI_SERVICE_BASE_URL is not configured; skipping outbound steering forward for session {} (eventId={}).",
                    sessionId, payload.eventId());
            return;
        }
        ensureApiKeyConfigured();

        String targetUrl = baseUrl + "/internal/api/v1/sessions/" + sessionId + "/steering";
        try {
            restClient.post()
                    .uri(targetUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(InternalApiKeyFilter.HEADER_NAME, internalApiKey)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Forwarded live steering event {} for session {} to Team 3.", payload.eventId(), sessionId);
        } catch (RestClientException ex) {
            throw new ExternalServiceException(
                    "Failed to forward live steering instruction to Team 3 AI Engine for session " + sessionId, ex);
        }
    }

    public void notifySessionEnded(UUID sessionId, Team3EndSessionRequestDto payload) {
        if (baseUrl.isEmpty()) {
            log.warn("AI_SERVICE_BASE_URL is not configured; skipping outbound end-session notification for session {} (eventId={}).",
                    sessionId, payload.eventId());
            return;
        }
        ensureApiKeyConfigured();

        String targetUrl = baseUrl + "/internal/api/v1/sessions/" + sessionId + "/end";
        try {
            restClient.post()
                    .uri(targetUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(InternalApiKeyFilter.HEADER_NAME, internalApiKey)
                    .body(payload)
                    .retrieve()
                    .toBodilessEntity();
            log.info("Sent end-session notification event {} for session {} to Team 3.", payload.eventId(), sessionId);
        } catch (RestClientException ex) {
            throw new ExternalServiceException(
                    "Failed to notify Team 3 AI Engine about ending session " + sessionId, ex);
        }
    }

    private void ensureApiKeyConfigured() {
        if (internalApiKey.isEmpty()) {
            throw new ExternalServiceException(
                    "TEAM3_INTERNAL_API_KEY must be configured when AI_SERVICE_BASE_URL is set");
        }
    }

    private static String normalizeBaseUrl(String rawBaseUrl) {
        if (rawBaseUrl == null || rawBaseUrl.isBlank()) {
            return "";
        }
        String trimmed = rawBaseUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
