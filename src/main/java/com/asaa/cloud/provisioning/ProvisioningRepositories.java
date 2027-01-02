package com.asaa.cloud.provisioning;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Every lookup is scoped by organization and project, so an id from another tenant can never match. */
interface CloudResourceRepository extends JpaRepository<CloudResource, UUID> {
    List<CloudResource> findByOrganizationIdAndProjectIdOrderByCreatedAt(UUID organizationId, UUID projectId);

    List<CloudResource> findByOrganizationIdAndProjectIdAndStateNotOrderByCreatedAt(UUID organizationId, UUID projectId,
                                                                                    ResourceState excluded);

    Optional<CloudResource> findByIdAndOrganizationIdAndProjectId(UUID id, UUID organizationId, UUID projectId);

    boolean existsByOrganizationIdAndProjectIdAndNameAndStateNotIn(UUID organizationId, UUID projectId, String name,
                                                                    Collection<ResourceState> excluded);

    /** Every live resource of one type at one provider, whatever its organization: for platform-wide limits only. */
    List<CloudResource> findByProviderIdAndTypeAndStateNot(String providerId, String type, ResourceState excluded);

    /** Serializes platform-wide limit checks of one provider until the transaction ends. */
    @Query(value = "SELECT count(*) FROM pg_advisory_xact_lock(hashtext('asaa-provider-limit:' || :providerId))",
        nativeQuery = true)
    long lockProviderLimits(@Param("providerId") String providerId);

    /** Everything that still counts against quota. */
    List<CloudResource> findByOrganizationIdAndStateNot(UUID organizationId, ResourceState excluded);
}

interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecord, IdempotencyRecord.Key> {
}

interface ResourceOperationRepository extends JpaRepository<ResourceOperation, UUID> {

    /**
     * Claims the next due operation for one of the given providers: queued or retry-due PENDING ones, and RUNNING
     * ones whose worker lease expired (the worker died). SKIP LOCKED lets several app instances poll safely:
     * a row another worker holds is skipped, never run twice. Must run inside a transaction.
     */
    @Query(value = """
        SELECT * FROM resource_operation
        WHERE provider_id IN (:providers)
          AND ((state = 'PENDING' AND next_attempt_at <= :now) OR (state = 'RUNNING' AND lease_until < :now))
        ORDER BY next_attempt_at
        LIMIT 1
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    Optional<ResourceOperation> claimNext(@Param("providers") Collection<String> providers, @Param("now") Instant now);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM ResourceOperation o WHERE o.id = :id")
    Optional<ResourceOperation> lockById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM ResourceOperation o WHERE o.id = :id AND o.organizationId = :organizationId")
    Optional<ResourceOperation> lockByIdAndOrganizationId(@Param("id") UUID id, @Param("organizationId") UUID organizationId);

    /** Locks a create that waits for capacity; a worker recording its result finishes first. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        SELECT o FROM ResourceOperation o WHERE o.resourceId = :resourceId AND o.organizationId = :organizationId
          AND o.waitingForCapacity = true AND o.state IN :states""")
    Optional<ResourceOperation> lockWaitingForCapacity(@Param("resourceId") UUID resourceId,
        @Param("organizationId") UUID organizationId, @Param("states") Collection<OperationState> states);

    /** True when a worker ever called the provider for this resource. */
    boolean existsByResourceIdAndStartedAtIsNotNull(UUID resourceId);

    Optional<ResourceOperation> findByIdAndOrganizationId(UUID id, UUID organizationId);

    Optional<ResourceOperation> findFirstByResourceIdAndStateIn(UUID resourceId, Collection<OperationState> states);

    List<ResourceOperation> findByOrganizationIdAndProjectIdAndStateIn(UUID organizationId, UUID projectId,
                                                                      Collection<OperationState> states);

    List<ResourceOperation> findByOrganizationIdAndResourceIdOrderByCreatedAt(UUID organizationId, UUID resourceId);
}

interface QuotaOverrideRepository extends JpaRepository<QuotaOverride, QuotaOverride.Key> {
    List<QuotaOverride> findByKeyOrganizationId(UUID organizationId);
}

interface PolicyRecordRepository extends JpaRepository<PolicyRecord, UUID> {
}

interface ApprovalRequestRepository extends JpaRepository<ApprovalRequest, UUID> {

    List<ApprovalRequest> findByOrganizationIdOrderByCreatedAtDesc(UUID organizationId);

    List<ApprovalRequest> findByOrganizationIdAndStateOrderByCreatedAtDesc(UUID organizationId, ApprovalState state);

    Optional<ApprovalRequest> findByIdAndOrganizationId(UUID id, UUID organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM ApprovalRequest a WHERE a.id = :id AND a.organizationId = :organizationId")
    Optional<ApprovalRequest> lockByIdAndOrganizationId(@Param("id") UUID id, @Param("organizationId") UUID organizationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT a FROM ApprovalRequest a WHERE a.resourceId = :resourceId AND a.state = com.asaa.cloud.provisioning.ApprovalState.PENDING")
    Optional<ApprovalRequest> lockPendingByResourceId(@Param("resourceId") UUID resourceId);

    boolean existsByResourceIdAndState(UUID resourceId, ApprovalState state);

    Optional<ApprovalRequest> findFirstByResourceIdAndState(UUID resourceId, ApprovalState state);

    List<ApprovalRequest> findByOrganizationIdAndProjectIdAndState(UUID organizationId, UUID projectId, ApprovalState state);

    List<ApprovalRequest> findTop50ByStateAndExpiresAtBeforeOrderByExpiresAt(ApprovalState state, Instant before);
}
