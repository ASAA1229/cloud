package com.asaa.cloud.tenancy;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface OrganizationRepository extends JpaRepository<Organization, UUID> {
    boolean existsBySlug(String slug);

    boolean existsBySlugAndIdNot(String slug, UUID id);

    long countByCreatedBy(UUID userId);

    /** Lets one person's organization creations through one at a time, so together they cannot pass the limit. */
    @Query(value = "SELECT id FROM app_user WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<UUID> lockCreator(@Param("id") UUID userId);

    /**
     * Serializes changes to one organization's members until the transaction ends. Take it before reading memberships:
     * otherwise two owners demoting each other at once would both still see two owners and leave none.
     * NO KEY UPDATE does not block inserts that only reference the organization.
     */
    @Query(value = "SELECT id FROM organization WHERE id = :id FOR NO KEY UPDATE", nativeQuery = true)
    Optional<UUID> lock(@Param("id") UUID id);
}

interface MembershipRepository extends JpaRepository<Membership, Membership.Key> {
    List<Membership> findByUserId(UUID userId);

    List<Membership> findByOrganizationId(UUID organizationId);

    long countByOrganizationIdAndRole(UUID organizationId, Role role);
}

/** Every lookup is scoped by organization, so a project id from another tenant can never match. */
interface ProjectRepository extends JpaRepository<Project, UUID> {
    List<Project> findByOrganizationIdOrderByCreatedAt(UUID organizationId);

    Optional<Project> findByIdAndOrganizationId(UUID id, UUID organizationId);

    boolean existsByOrganizationIdAndSlug(UUID organizationId, String slug);

    boolean existsByOrganizationIdAndSlugAndIdNot(UUID organizationId, String slug, UUID id);
}
