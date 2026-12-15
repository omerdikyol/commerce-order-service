package com.commerce.orderservice.ratelimit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Service;

@Service
public class RateLimiterService {

    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final Counter rejectedCounter;

    public RateLimiterService(MeterRegistry meterRegistry) {
        this.rejectedCounter = Counter.builder("ratelimit.rejected")
                .description("HTTP requests rejected with 429 Too Many Requests")
                .register(meterRegistry);
    }

    public record Decision(boolean allowed, int limit, int remaining, long retryAfterSeconds) {
    }

    public Decision tryConsume(String key, int capacity, double refillPerSecond) {
        TokenBucket bucket = buckets.computeIfAbsent(key, k -> new TokenBucket(capacity, refillPerSecond));
        Decision decision = bucket.tryConsume();
        if (!decision.allowed()) {
            rejectedCounter.increment();
        }
        return decision;
    }

    public void reset() {
        buckets.clear();
    }

    private static final class TokenBucket {
        private final int capacity;
        private final double refillPerNano;
        private double tokens;
        private long lastRefillNanos;

        TokenBucket(int capacity, double refillPerSecond) {
            this.capacity = capacity;
            this.refillPerNano = refillPerSecond / TimeUnit.SECONDS.toNanos(1);
            this.tokens = capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        synchronized Decision tryConsume() {
            long now = System.nanoTime();
            long elapsed = Math.max(0L, now - lastRefillNanos);
            if (elapsed > 0) {
                tokens = Math.min(capacity, tokens + elapsed * refillPerNano);
                lastRefillNanos = now;
            }
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return new Decision(true, capacity, (int) Math.floor(tokens), 0L);
            }
            double missing = 1.0 - tokens;
            long retryAfter = Math.max(1L, (long) Math.ceil(missing / (refillPerNano * TimeUnit.SECONDS.toNanos(1))));
            return new Decision(false, capacity, 0, retryAfter);
        }
    }
}
