package com.asaa.cloud.platform;

import java.util.List;
import java.util.Locale;

/**
 * Status of one platform service, computed from real checks (never a fixed label).
 * <ul>
 * <li>PLANNED: no implementation in this build.</li>
 * <li>UNAVAILABLE: a dependency the service cannot work without (the database) is down.</li>
 * <li>CONFIGURATION_REQUIRED: implemented, but a required setting or a real backend/provider is missing.</li>
 * <li>DEGRADED: works, but a health check failed (for example the identity provider is unreachable).</li>
 * <li>OPERATIONAL: implemented, configured, dependencies reachable and every health check passes.</li>
 * </ul>
 */
public enum ServiceStatus {
    OPERATIONAL, DEGRADED, UNAVAILABLE, CONFIGURATION_REQUIRED, PLANNED;

    /** What a failed check of this kind does to the status. ADVISORY checks are informational only. */
    public enum Kind { IMPLEMENTATION, DEPENDENCY, CONFIGURATION, HEALTH, ADVISORY }

    public record Check(String name, Kind kind, boolean passed, String detail) {
        public static Check of(String name, Kind kind, boolean passed, String detail) {
            return new Check(name, kind, passed, detail);
        }
    }

    /** Lower-case wire value, e.g. {@code configuration_required}. */
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Precedence: missing implementation, then a dependency down, then missing configuration, then a failed health
     * check. OPERATIONAL only when nothing but advisory checks failed (and at least one check ran).
     */
    public static ServiceStatus decide(List<Check> checks) {
        if (checks.isEmpty() || failed(checks, Kind.IMPLEMENTATION)) {
            return PLANNED;
        }
        if (failed(checks, Kind.DEPENDENCY)) {
            return UNAVAILABLE;
        }
        if (failed(checks, Kind.CONFIGURATION)) {
            return CONFIGURATION_REQUIRED;
        }
        if (failed(checks, Kind.HEALTH)) {
            return DEGRADED;
        }
        return OPERATIONAL;
    }

    private static boolean failed(List<Check> checks, Kind kind) {
        return checks.stream().anyMatch(c -> c.kind() == kind && !c.passed());
    }
}
