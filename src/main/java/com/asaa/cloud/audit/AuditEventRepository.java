package com.asaa.cloud.audit;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditEventRepository extends JpaRepository<AuditEvent, Long> {

    List<AuditEvent> findByOrganizationIdOrderByIdDesc(UUID organizationId, Pageable page);

    /** Export page: events in [from, to) after a cursor id, oldest first. */
    List<AuditEvent> findByOrganizationIdAndOccurredAtGreaterThanEqualAndOccurredAtLessThanAndIdGreaterThanOrderByIdAsc(
        UUID organizationId, Instant from, Instant to, long afterId, Pageable page);
}
