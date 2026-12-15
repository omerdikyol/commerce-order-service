package com.commerce.orderservice.audit.service;

import com.commerce.orderservice.audit.entity.AuditLog;
import com.commerce.orderservice.audit.repository.AuditLogRepository;
import com.commerce.orderservice.outbox.service.TraceContextSupport;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuditLogService {

    private final AuditLogRepository auditLogRepository;
    private final TraceContextSupport traceContextSupport;
    private final ObjectMapper objectMapper;

    @Transactional
    public AuditLog record(Long actorUserId, String action, String resourceType, String resourceId, Map<String, Object> details) {
        String metadata = null;
        if (details != null && !details.isEmpty()) {
            try {
                metadata = objectMapper.writeValueAsString(details);
            } catch (JsonProcessingException ex) {
                metadata = details.toString();
            }
        }
        return auditLogRepository.save(AuditLog.builder()
                .actorUserId(actorUserId)
                .action(action)
                .resourceType(resourceType)
                .resourceId(resourceId)
                .traceId(traceContextSupport.currentTraceId())
                .requestId(MDC.get("requestId"))
                .metadata(metadata)
                .build());
    }

    @Transactional(readOnly = true)
    public Page<AuditLog> listAuditLogs(Long actorUserId, Pageable pageable) {
        if (actorUserId != null) {
            return auditLogRepository.findByActorUserIdOrderByCreatedAtDesc(actorUserId, pageable);
        }
        return auditLogRepository.findAll(pageable);
    }
}
