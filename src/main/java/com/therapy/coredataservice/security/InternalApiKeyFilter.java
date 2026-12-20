package com.therapy.coredataservice.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Validates the {@code X-Internal-Service-Key} header on {@code /internal/api/v1/**}
 * (Contract 5 with Teams 3 &amp; 5).
 * <p>
 * Issue #31 (R2 · LIVE-1) – internal key isolation:
 * <ul>
 *   <li>The Team 3 inbound key grants {@code ROLE_TEAM3_AI} (plus {@code ROLE_INTERNAL_SERVICE}
 *       for backward compatibility before cutover). Only this role may reach the LIVE-1
 *       {@code /internal/api/v1/sessions/**} paths.</li>
 *   <li>A separate Team 5 key, when configured, grants {@code ROLE_TEAM5_ORCHESTRATOR} only,
 *       which the authorization rules keep out of the LIVE-1 session paths.</li>
 *   <li>Every {@code /internal/api/v1/**} response carries {@code Cache-Control: no-store}.</li>
 * </ul>
 * A missing or unrecognized key returns 401. Not a {@code @Component} on purpose, so Spring Boot
 * does not also register it as a plain servlet filter.
 */
public class InternalApiKeyFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-Internal-Service-Key";

    /** Legacy role, still granted to the Team 3 key so pre-cutover rules keep working. */
    public static final String ROLE_INTERNAL_SERVICE = "ROLE_INTERNAL_SERVICE";
    public static final String ROLE_TEAM3_AI = "ROLE_TEAM3_AI";
    public static final String ROLE_TEAM5_ORCHESTRATOR = "ROLE_TEAM5_ORCHESTRATOR";

    static final String TEAM3_PRINCIPAL = "team3-ai-service";
    static final String TEAM5_PRINCIPAL = "team5-orchestrator";

    private final byte[] team3Key;
    private final byte[] team5Key; // null when Team 5 access is not configured
    private final SecurityErrorWriter errorWriter;

    public InternalApiKeyFilter(String team3Key, String team5Key, SecurityErrorWriter errorWriter) {
        if (team3Key == null || team3Key.isBlank()) {
            throw new IllegalStateException(
                    "Team 3 inbound key (app.security.team3-inbound-key / INTERNAL_SERVICE_API_KEY) must be set");
        }
        this.team3Key = team3Key.getBytes(StandardCharsets.UTF_8);
        this.team5Key = (team5Key == null || team5Key.isBlank()) ? null : team5Key.getBytes(StandardCharsets.UTF_8);
        this.errorWriter = errorWriter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(request.getContextPath() + "/internal/api/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        // Internal LIVE-1 responses must never be cached.
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");

        byte[] provided = headerBytes(request);
        if (provided != null && MessageDigest.isEqual(team3Key, provided)) {
            authenticate(TEAM3_PRINCIPAL,
                    List.of(new SimpleGrantedAuthority(ROLE_TEAM3_AI),
                            new SimpleGrantedAuthority(ROLE_INTERNAL_SERVICE)));
            filterChain.doFilter(request, response);
            return;
        }
        if (team5Key != null && provided != null && MessageDigest.isEqual(team5Key, provided)) {
            authenticate(TEAM5_PRINCIPAL,
                    List.of(new SimpleGrantedAuthority(ROLE_TEAM5_ORCHESTRATOR)));
            filterChain.doFilter(request, response);
            return;
        }

        errorWriter.write(request, response, HttpStatus.UNAUTHORIZED,
                "Missing or invalid " + HEADER_NAME + " header");
    }

    private static byte[] headerBytes(HttpServletRequest request) {
        String provided = request.getHeader(HEADER_NAME);
        return provided == null ? null : provided.getBytes(StandardCharsets.UTF_8);
    }

    private static void authenticate(String principal, List<SimpleGrantedAuthority> authorities) {
        UsernamePasswordAuthenticationToken authentication =
                new UsernamePasswordAuthenticationToken(principal, null, authorities);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
    }
}
