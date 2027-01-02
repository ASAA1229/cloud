package com.asaa.cloud.audit;

import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.web.RequestIdFilter;

/**
 * Writes audit records in their own transaction, so a denial is recorded even though the request then fails
 * and its own transaction rolls back.
 */
@Service
public class AuditService {

    private final AuditEventRepository events;
    private final RowSecurity rowSecurity;

    public AuditService(AuditEventRepository events, RowSecurity rowSecurity) {
        this.events = events;
        this.rowSecurity = rowSecurity;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void success(UUID actor, UUID organizationId, String action, String targetType, Object targetId) {
        record(actor, organizationId, action, targetType, targetId, AuditEvent.Outcome.SUCCESS, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void denied(UUID actor, UUID organizationId, String action, String targetType, Object targetId, String reason) {
        record(actor, organizationId, action, targetType, targetId, AuditEvent.Outcome.DENIED, reason);
    }

    /**
     * Records a success in the caller's transaction, so the event exists only if the change commits and needs no second
     * connection while the caller holds a lock others wait for. It must be the last thing that takes a lock: it keeps
     * the organization's audit chain locked until commit. Flush pending entity changes first.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void successAtCommit(UUID actor, UUID organizationId, String action, String targetType, Object targetId) {
        record(actor, organizationId, action, targetType, targetId, AuditEvent.Outcome.SUCCESS, null);
    }

    private void record(UUID actor, UUID organizationId, String action, String targetType, Object targetId,
                        AuditEvent.Outcome outcome, String detail) {
        AuditEvent event = new AuditEvent(actor, organizationId, action, targetType,
            targetId == null ? null : targetId.toString(), outcome, currentRequestId(), detail);
        if (organizationId == null) {
            rowSecurity.platform(PlatformPath.AUDIT_WITHOUT_ORGANIZATION, () -> events.save(event));
        } else {
            rowSecurity.enter(organizationId);
            events.save(event);
        }
    }

    private static String currentRequestId() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        Object id = attributes == null ? null
            : attributes.getAttribute(RequestIdFilter.ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return id == null ? null : id.toString();
    }
}
