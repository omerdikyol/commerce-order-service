package com.commerce.orderservice.outbox.service;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.TraceContext;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class TraceContextSupport {

    private final Tracer tracer;
    private final Propagator propagator;

    public TraceContextSupport(
            @Autowired(required = false) Tracer tracer,
            @Autowired(required = false) Propagator propagator
    ) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public String currentTraceparent() {
        if (tracer == null || propagator == null) {
            return null;
        }
        Span current = tracer.currentSpan();
        if (current == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        propagator.inject(current.context(), carrier, Map::put);
        return carrier.get("traceparent");
    }

    public <T> T runInExtractedSpan(String spanName, String traceparent, Supplier<T> action) {
        if (tracer == null || propagator == null) {
            return action.get();
        }
        Span span;
        if (traceparent != null && !traceparent.isBlank()) {
            Map<String, String> carrier = Map.of("traceparent", traceparent);
            Span.Builder builder = propagator.extract(carrier, Map::get);
            span = builder.name(spanName).start();
        } else {
            span = tracer.nextSpan().name(spanName).start();
        }
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            return action.get();
        } catch (RuntimeException ex) {
            span.error(ex);
            throw ex;
        } finally {
            span.end();
        }
    }

    public void runInExtractedSpan(String spanName, String traceparent, Runnable action) {
        runInExtractedSpan(spanName, traceparent, () -> {
            action.run();
            return null;
        });
    }

    public String currentTraceId() {
        if (tracer == null || tracer.currentSpan() == null) {
            return null;
        }
        TraceContext ctx = tracer.currentSpan().context();
        return ctx != null ? ctx.traceId() : null;
    }
}
