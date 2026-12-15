package com.commerce.orderservice.ratelimit;

import com.commerce.orderservice.exception.ApiErrorResponse;
import com.commerce.orderservice.security.SecurityUserPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiterService rateLimiterService;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final int authCapacity;
    private final double authRefillPerSecond;
    private final int apiCapacity;
    private final double apiRefillPerSecond;

    public RateLimitFilter(
            RateLimiterService rateLimiterService,
            ObjectMapper objectMapper,
            @Value("${app.ratelimit.enabled:true}") boolean enabled,
            @Value("${app.ratelimit.auth.capacity:20}") int authCapacity,
            @Value("${app.ratelimit.auth.refill-per-second:0.5}") double authRefillPerSecond,
            @Value("${app.ratelimit.api.capacity:120}") int apiCapacity,
            @Value("${app.ratelimit.api.refill-per-second:10.0}") double apiRefillPerSecond
    ) {
        this.rateLimiterService = rateLimiterService;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.authCapacity = authCapacity;
        this.authRefillPerSecond = authRefillPerSecond;
        this.apiCapacity = apiCapacity;
        this.apiRefillPerSecond = apiRefillPerSecond;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!enabled) {
            filterChain.doFilter(request, response);
            return;
        }

        // Match on the decoded path Spring MVC routes on: getRequestURI() would let /api/%61uth/login through.
        String path = UrlPathHelper.defaultInstance.getPathWithinApplication(request);
        RateLimiterService.Decision decision;
        if (path.startsWith("/api/auth/")) {
            String key = "auth:" + clientIp(request);
            decision = rateLimiterService.tryConsume(key, authCapacity, authRefillPerSecond);
        } else if (path.startsWith("/api/orders") || path.startsWith("/api/wallet") || path.startsWith("/api/webhooks")) {
            String key = "api:" + actorKey(request);
            decision = rateLimiterService.tryConsume(key, apiCapacity, apiRefillPerSecond);
        } else {
            filterChain.doFilter(request, response);
            return;
        }

        response.setHeader("X-RateLimit-Limit", String.valueOf(decision.limit()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(decision.remaining()));

        if (!decision.allowed()) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ApiErrorResponse error = ApiErrorResponse.builder()
                    .timestamp(Instant.now())
                    .requestId(MDC.get("requestId"))
                    .status(HttpStatus.TOO_MANY_REQUESTS.value())
                    .error(HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase())
                    .message("Rate limit exceeded. Retry after " + decision.retryAfterSeconds() + "s.")
                    .path(request.getRequestURI())
                    .build();
            objectMapper.writeValue(response.getWriter(), error);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private String actorKey(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof SecurityUserPrincipal principal) {
            return "user:" + principal.getUserId();
        }
        return "ip:" + clientIp(request);
    }

    // Never read X-Forwarded-For here: Tomcat's RemoteIpValve resolves it, and only for peers in TRUSTED_PROXIES.
    private String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }
}
