package com.asaa.cloud.provisioning;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import jakarta.persistence.EntityManager;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import com.asaa.cloud.web.ApiExceptions;

/**
 * Per-organization quotas (RES-06, BIL-02). Limits come from configuration (asaa.cloud.quotas.*), with optional
 * per-organization overrides in organization_quota. Every resource that is not DELETED counts, including FAILED
 * ones, until it is deleted. Checks run under a row lock on the organization, so concurrent creates cannot
 * overshoot a limit together.
 */
@Service
public class QuotaService {

    public record Metric(String key, String description, long defaultLimit) {
    }

    public record Usage(String metric, String description, long limit, long used, long remaining) {
        static Usage of(String metric, String description, long limit, long used) {
            return new Usage(metric, description, limit, used, Math.max(0, limit - used));
        }
    }

    static final List<Metric> METRICS = List.of(
        new Metric("resources.total", "Resources of any type", 25),
        new Metric("compute.vm.count", "Virtual machines", 5),
        new Metric("compute.vcpus", "Virtual CPUs across all virtual machines", 16),
        new Metric("compute.memory-gb", "Memory (GiB) across all virtual machines", 32),
        new Metric("storage.bucket.count", "Storage buckets", 10));

    private final Environment environment;
    private final CloudResourceRepository resources;
    private final QuotaOverrideRepository overrides;
    private final EntityManager entityManager;

    QuotaService(Environment environment, CloudResourceRepository resources, QuotaOverrideRepository overrides,
                 EntityManager entityManager) {
        this.environment = environment;
        this.resources = resources;
        this.overrides = overrides;
        this.entityManager = entityManager;
    }

    /** What one resource of this type and spec consumes, per metric. */
    static Map<String, Long> footprint(String type, Map<String, Object> spec) {
        Map<String, Long> delta = new LinkedHashMap<>();
        delta.put("resources.total", 1L);
        if (ResourceCatalog.COMPUTE_VM.equals(type)) {
            delta.put("compute.vm.count", 1L);
            delta.put("compute.vcpus", number(spec.get("vcpus")));
            delta.put("compute.memory-gb", number(spec.get("memoryGb")));
        } else if (ResourceCatalog.STORAGE_BUCKET.equals(type)) {
            delta.put("storage.bucket.count", 1L);
        }
        return delta;
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    public List<Usage> usage(UUID organizationId) {
        Map<String, Long> used = new LinkedHashMap<>();
        for (CloudResource r : resources.findByOrganizationIdAndStateNot(organizationId, ResourceState.DELETED)) {
            footprint(r.getType(), ProvisioningService.specOf(r)).forEach((k, v) -> used.merge(k, v, Long::sum));
        }
        Map<String, Long> limits = limits(organizationId);
        return METRICS.stream()
            .map(m -> Usage.of(m.key(), m.description(), limits.get(m.key()), used.getOrDefault(m.key(), 0L)))
            .toList();
    }

    /**
     * Serializes quota checks per organization (row lock held until the caller's transaction ends), then refuses
     * the request if any metric would go over its limit.
     */
    public void checkAndReserve(UUID organizationId, String type, Map<String, Object> spec) {
        entityManager.createNativeQuery("SELECT id FROM organization WHERE id = :id FOR NO KEY UPDATE")
            .setParameter("id", organizationId).getResultList();
        Map<String, Usage> current = usage(organizationId).stream()
            .collect(Collectors.toMap(Usage::metric, Function.identity()));
        List<String> exceeded = new ArrayList<>();
        footprint(type, spec).forEach((metric, delta) -> {
            Usage u = current.get(metric);
            if (u != null && delta > 0 && u.used() + delta > u.limit()) {
                exceeded.add(metric + " (limit " + u.limit() + ", in use " + u.used() + ", requested " + delta + ")");
            }
        });
        if (!exceeded.isEmpty()) {
            throw new ApiExceptions.QuotaExceeded("Quota exceeded: " + String.join("; ", exceeded)
                + ". Delete unused or failed resources, or ask a platform operator to raise the limit.");
        }
    }

    /** Why a resource that already counts no longer fits the limits in force now, or null. */
    String overLimit(UUID organizationId, String type, Map<String, Object> spec) {
        Map<String, Long> own = footprint(type, spec);
        List<String> exceeded = usage(organizationId).stream()
            .filter(u -> own.getOrDefault(u.metric(), 0L) > 0 && u.used() > u.limit())
            .map(u -> u.metric() + " (limit " + u.limit() + ", in use " + u.used() + " including this one)").toList();
        return exceeded.isEmpty() ? null : String.join("; ", exceeded);
    }

    private Map<String, Long> limits(UUID organizationId) {
        Map<String, Long> limits = new LinkedHashMap<>();
        for (Metric m : METRICS) {
            limits.put(m.key(), environment.getProperty("asaa.cloud.quotas." + m.key(), Long.class, m.defaultLimit()));
        }
        overrides.findByKeyOrganizationId(organizationId)
            .forEach(o -> limits.computeIfPresent(o.getKey().metric(), (k, v) -> o.getLimitValue()));
        return limits;
    }
}
