package com.asaa.cloud.provisioning;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

/** Every lookup is scoped by organization and project, so an id from another tenant can never match. */
interface CloudResourceRepository extends JpaRepository<CloudResource, UUID> {
    List<CloudResource> findByOrganizationIdAndProjectIdOrderByCreatedAt(UUID organizationId, UUID projectId);

    List<CloudResource> findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(UUID organizationId, UUID projectId,
                                                                                    ResourceState excluded);

    Optional<CloudResource> findByIdAndOrganizationIdAndProjectId(UUID id, UUID organizationId, UUID projectId);

    boolean existsByOrganizationIdAndProjectIdAndNameAndStateNotIn(UUID organizationId, UUID projectId, String name,
                                                                    Collection<ResourceState> excluded);
}

interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, IdempotencyRecord.Key> {
}
