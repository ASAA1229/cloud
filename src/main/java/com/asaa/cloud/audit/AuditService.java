package com.asaa.cloud.audit;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import com.asaa.cloud.web.RequestIdFilter;

/**
 * Writes audit records in their own transaction, so a denial is recorded even though the request then fails
 * and its own transaction rolls back.
 */
@Service
public class AuditService {

    private final AuditEventRepository events;

    public AuditService(AuditEventRepository events) {
        this.events = events;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void success(UUID actor, UUID organizationId, String action, String targetType, Object targetId) {
        record(actor, organizationId, action, targetType, targetId, AuditEvent.Outcome.SUCCESS, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void denied(UUID actor, UUID organizationId, String action, String targetType, Object targetId, String reason) {
        record(actor, organizationId, action, targetType, targetId, AuditEvent.Outcome.DENIED, reason);
    }

    private void record(UUID actor, UUID organizationId, String action, String targetType, Object targetId,
                        AuditEvent.Outcome outcome, String detail) {
        events.save(new AuditEvent(actor, organizationId, action, targetType,
            targetId == null ? null : targetId.toString(), outcome, currentRequestId(), detail));
    }

    private static String currentRequestId() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        Object id = attributes == null ? null
            : attributes.getAttribute(RequestIdFilter.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return id == null ? null : id.toString();
    }
}
