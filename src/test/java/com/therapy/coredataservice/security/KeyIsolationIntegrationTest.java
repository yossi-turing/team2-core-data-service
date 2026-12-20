package com.therapy.coredataservice.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Issue #31 (Contract 5 R2 · LIVE-1): internal service-key isolation.
 * Team 3 key reaches the LIVE-1 session paths; Team 5 key is forbidden there; the legacy
 * fallback key is rejected once a dedicated Team 3 key is configured; every internal response
 * carries {@code Cache-Control: no-store}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:key_isolation_test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect",
        "app.security.internal-service-key=legacy-fallback-key",
        "app.security.team3-inbound-key=team3-secret-key",
        "app.security.team5-inbound-key=team5-secret-key"
})
class KeyIsolationIntegrationTest {

    private static final String CONTEXT_PATH =
            "/internal/api/v1/sessions/" + UUID.randomUUID() + "/context";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void team3KeyPassesSecurityOnLiveSessionPaths() throws Exception {
        int status = mockMvc.perform(get(CONTEXT_PATH)
                        .header(InternalApiKeyFilter.HEADER_NAME, "team3-secret-key"))
                .andReturn().getResponse().getStatus();

        // Passed the security layer (missing session yields 404, never 401/403).
        assertThat(status).isNotIn(401, 403);
    }

    @Test
    void team5KeyIsForbiddenOnLiveSessionPaths() throws Exception {
        mockMvc.perform(get(CONTEXT_PATH)
                        .header(InternalApiKeyFilter.HEADER_NAME, "team5-secret-key"))
                .andExpect(status().isForbidden());
    }

    @Test
    void legacyFallbackKeyIsRejectedWhenDedicatedTeam3KeyIsSet() throws Exception {
        mockMvc.perform(get(CONTEXT_PATH)
                        .header(InternalApiKeyFilter.HEADER_NAME, "legacy-fallback-key"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void missingOrWrongKeyIsUnauthorized() throws Exception {
        mockMvc.perform(get(CONTEXT_PATH)).andExpect(status().isUnauthorized());
        mockMvc.perform(get(CONTEXT_PATH)
                        .header(InternalApiKeyFilter.HEADER_NAME, "nope"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void externalBearerTokenCannotReachInternalPaths() throws Exception {
        mockMvc.perform(get(CONTEXT_PATH)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not.a.valid.token"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void internalResponsesAreNotCacheable() throws Exception {
        MvcResult result = mockMvc.perform(get(CONTEXT_PATH)
                        .header(InternalApiKeyFilter.HEADER_NAME, "team3-secret-key"))
                .andReturn();
        assertThat(result.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");

        // Also present on the 401 path.
        MvcResult unauth = mockMvc.perform(get(CONTEXT_PATH)).andReturn();
        assertThat(unauth.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }
}
