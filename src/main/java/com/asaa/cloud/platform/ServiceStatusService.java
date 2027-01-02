package com.asaa.cloud.platform;

import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import com.asaa.cloud.platform.ServiceStatus.Check;
import com.asaa.cloud.platform.ServiceStatus.Kind;
import com.asaa.cloud.provisioning.ProviderAdapter;
import com.asaa.cloud.provisioning.ResourceCatalog;
import com.asaa.cloud.provisioning.oci.OciSettings;
import com.asaa.cloud.rowsecurity.RowSecurity;
import com.asaa.cloud.storage.StorageBackend;
import com.asaa.cloud.storage.StorageSettings;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * Computes the status of each platform service from real checks: is it implemented in this build, is its configuration
 * complete, is the database reachable, is a real (not simulated) backend or provider enabled, and does its health check
 * pass. Nothing here is a fixed label. Results are cached for a few seconds because the overview is public; the checks
 * never expose hosts, URLs or secrets, only what passed and what is missing.
 */
@Service
public class ServiceStatusService {

    private static final Duration CACHE = Duration.ofSeconds(10);
    private static final Duration DATABASE_TTL = Duration.ofSeconds(15);

    public record ServiceView(String id, String name, String status, String summary, boolean simulated, List<Check> checks) {
    }

    private final ObjectProvider<DataSource> dataSource;
    private final ObjectProvider<ResourceCatalog> catalog;
    private final ObjectProvider<StorageBackend> storageBackend;
    private final ObjectProvider<StorageSettings> storageSettings;
    private final ObjectProvider<MeterRegistry> meters;
    private final ObjectProvider<OciSettings> oracle;
    private final ObjectProvider<RowSecurity> rowSecurity;
    private final String issuer;
    private final IdentityProviderProbe identityProvider;
    private final boolean scrapeTokenConfigured;

    private volatile Instant computedAt = Instant.EPOCH;
    private volatile List<ServiceView> cached = List.of();
    private volatile Instant databaseCheckedAt = Instant.EPOCH;
    private volatile Check database;

    public ServiceStatusService(ObjectProvider<DataSource> dataSource, ObjectProvider<ResourceCatalog> catalog,
                                ObjectProvider<StorageBackend> storageBackend, ObjectProvider<StorageSettings> storageSettings,
                                ObjectProvider<MeterRegistry> meters, ObjectProvider<OciSettings> oracle,
                                ObjectProvider<RowSecurity> rowSecurity,
                                @Value("${asaa.cloud.oidc.issuer-uri:}") String issuer,
                                @Value("${asaa.cloud.oidc.jwk-set-uri:}") String jwkSetUri,
                                @Value("${asaa.cloud.metrics.scrape-token:}") String scrapeToken) {
        this.dataSource = dataSource;
        this.catalog = catalog;
        this.storageBackend = storageBackend;
        this.storageSettings = storageSettings;
        this.meters = meters;
        this.oracle = oracle;
        this.rowSecurity = rowSecurity;
        this.issuer = issuer == null ? "" : issuer.strip().replaceAll("/+$", "");
        String keySet = jwkSetUri == null ? "" : jwkSetUri.strip();
        this.identityProvider = this.issuer.isEmpty() ? null : new IdentityProviderProbe(
            keySet.isEmpty() ? this.issuer + "/.well-known/openid-configuration" : keySet, IdentityProviderProbe.Timing.DEFAULT);
        this.scrapeTokenConfigured = scrapeToken != null && !scrapeToken.isBlank();
    }

    public List<ServiceView> services() {
        Instant now = Instant.now();
        if (now.isBefore(computedAt.plus(CACHE)) && !cached.isEmpty()) {
            return cached;
        }
        List<ServiceView> result = List.of(identity(), compute(), storage(), network(), monitoring());
        cached = result;
        computedAt = now;
        return result;
    }

    private ServiceView identity() {
        List<Check> checks = new ArrayList<>();
        checks.add(Check.of("Implementation", Kind.IMPLEMENTATION, true,
            "Organizations, members and roles, service accounts, API keys and the audit log"));
        checks.add(databaseCheck());
        boolean configured = StringUtils.hasText(issuer);
        checks.add(Check.of("OIDC issuer configured", Kind.CONFIGURATION, configured,
            configured ? "Sign-in is delegated to the configured OIDC provider"
                : "Set ASAA_CLOUD_OIDC_ISSUER_URI (and the audience); until then every token is rejected"));
        if (configured) {
            checks.add(identityProviderCheck());
        }
        RowSecurity.State separation = Optional.ofNullable(rowSecurity.getIfAvailable()).map(RowSecurity::state)
            .orElse(new RowSecurity.State(false, "Not active: no database is configured"));
        // A note, not an outage: without this second layer everything works and the first one still applies.
        checks.add(Check.of("Row-level security between organizations", Kind.ADVISORY, separation.active(), separation.detail()));
        return view("identity", "Identity & Access", false, checks);
    }

    private ServiceView compute() {
        List<Check> checks = new ArrayList<>();
        checks.add(Check.of("Implementation", Kind.IMPLEMENTATION, true,
            "Instance lifecycle API: create, start, stop, restart, delete, with quotas, policy and approvals"));
        checks.add(databaseCheck());
        Optional<ProviderAdapter> provider = providerFor(ResourceCatalog.COMPUTE_VM);
        checks.add(providerCheck(provider, "Real compute provider",
            "Only the local simulator is connected: no server runs. " + setupHint()));
        providerHealth(provider).ifPresent(checks::add);
        return view("compute", "Compute", provider.map(ProviderAdapter::simulated).orElse(false), checks);
    }

    private ServiceView network() {
        List<Check> checks = new ArrayList<>();
        checks.add(Check.of("Implementation", Kind.IMPLEMENTATION, true,
            "Virtual networks, subnets, firewall rules and public IP reservations, with validation"));
        checks.add(databaseCheck());
        Optional<ProviderAdapter> provider = providerFor(ResourceCatalog.NETWORK_VPC);
        checks.add(providerCheck(provider, "Real network provider",
            "Only the local simulator is connected: no network exists. " + setupHint()));
        providerHealth(provider).ifPresent(checks::add);
        return view("network", "Networking", provider.map(ProviderAdapter::simulated).orElse(false), checks);
    }

    private ServiceView storage() {
        List<Check> checks = new ArrayList<>();
        StorageBackend backend = storageBackend.getIfAvailable();
        if (backend == null) {
            checks.add(Check.of("Implementation", Kind.IMPLEMENTATION, false, "No storage backend is active"));
            return view("storage", "Object Storage", false, checks);
        }
        StorageBackend.Readiness readiness = backend.readiness();
        checks.add(Check.of("Implementation", Kind.IMPLEMENTATION, readiness.implemented(),
            readiness.implemented() ? "Buckets, uploads, downloads, signed links; backend: " + backend.displayName()
                : backend.displayName()));
        checks.add(databaseCheck());
        checks.add(Check.of("Storage backend configured", Kind.CONFIGURATION, readiness.configured(), readiness.detail()));
        Optional<ProviderAdapter> provider = providerFor(ResourceCatalog.STORAGE_BUCKET);
        checks.add(providerCheck(provider, "Bucket provider enabled",
            "Buckets would be created by a simulated provider; enable the object store (asaa.cloud.storage.object-store.enabled)"));
        checks.add(Check.of("Storage backend healthy", Kind.HEALTH, readiness.healthy(), readiness.detail()));
        StorageSettings settings = storageSettings.getIfAvailable();
        boolean keyed = settings != null && settings.signingKeyConfigured();
        checks.add(Check.of("Signed-link key configured", Kind.HEALTH, keyed,
            keyed ? "Download links are signed with the configured key"
                : "Set ASAA_STORAGE_SIGNING_KEY (32+ characters): until then links are signed with a per-process key and "
                    + "stop working after a restart"));
        return view("storage", "Object Storage", provider.map(ProviderAdapter::simulated).orElse(false), checks);
    }

    private ServiceView monitoring() {
        List<Check> checks = new ArrayList<>();
        boolean registry = meters.getIfAvailable() != null;
        checks.add(Check.of("Implementation", Kind.IMPLEMENTATION, registry,
            registry ? "Service health, API request rates, error rates and latency from the metrics registry"
                : "No metrics registry is active"));
        checks.add(databaseCheck());
        checks.add(Check.of("Prometheus scrape endpoint", Kind.ADVISORY, scrapeTokenConfigured,
            scrapeTokenConfigured ? "/actuator/prometheus is open to the configured scrape token"
                : "Optional: set ASAA_METRICS_SCRAPE_TOKEN to let an external Prometheus collect metrics"));
        return view("observability", "Monitoring", false, checks);
    }

    private Optional<ProviderAdapter> providerFor(String type) {
        ResourceCatalog resourceCatalog = catalog.getIfAvailable();
        return resourceCatalog == null ? Optional.empty() : resourceCatalog.connectedProvider(type);
    }

    private String setupHint() {
        OciSettings settings = oracle.getIfAvailable();
        return settings == null ? "A real provider is not configured" : settings.setupHint();
    }

    private static Optional<Check> providerHealth(Optional<ProviderAdapter> provider) {
        return provider.filter(p -> !p.simulated()).map(ProviderAdapter::health)
            .map(h -> Check.of("Provider reachable", Kind.HEALTH, h.ok(), h.detail()));
    }

    private static Check providerCheck(Optional<ProviderAdapter> provider, String name, String simulatedDetail) {
        if (provider.isEmpty()) {
            return Check.of(name, Kind.CONFIGURATION, false, "No enabled provider supports this service");
        }
        ProviderAdapter p = provider.get();
        return p.simulated()
            ? Check.of(name, Kind.CONFIGURATION, false, simulatedDetail)
            : Check.of(name, Kind.CONFIGURATION, true, "Provider: " + p.displayName());
    }

    private static ServiceView view(String id, String name, boolean simulated, List<Check> checks) {
        ServiceStatus status = ServiceStatus.decide(checks);
        String summary = switch (status) {
            case OPERATIONAL -> "All checks pass";
            case PLANNED -> firstFailed(checks, Kind.IMPLEMENTATION);
            case UNAVAILABLE -> firstFailed(checks, Kind.DEPENDENCY);
            case CONFIGURATION_REQUIRED -> firstFailed(checks, Kind.CONFIGURATION);
            case DEGRADED -> firstFailed(checks, Kind.HEALTH);
        };
        return new ServiceView(id, name, status.wire(), summary, simulated, List.copyOf(checks));
    }

    private static String firstFailed(List<Check> checks, Kind kind) {
        return checks.stream().filter(c -> c.kind() == kind && !c.passed()).map(Check::detail).findFirst().orElse("");
    }

    private Check databaseCheck() {
        Instant now = Instant.now();
        Check last = database;
        if (last != null && now.isBefore(databaseCheckedAt.plus(DATABASE_TTL))) {
            return last;
        }
        DataSource ds = dataSource.getIfAvailable();
        boolean ok = false;
        if (ds != null) {
            try (Connection connection = ds.getConnection()) {
                ok = connection.isValid(1);
            } catch (Exception e) {
                ok = false;
            }
        }
        Check result = Check.of("Database reachable", Kind.DEPENDENCY, ok,
            ds == null ? "No database is configured" : ok ? "The platform database answers" : "The platform database does not answer");
        database = result;
        databaseCheckedAt = now;
        return result;
    }

    /** GET of the provider's discovery document (or its key set when one is configured); 2xx counts as reachable. */
    private Check identityProviderCheck() {
        return switch (identityProvider.check()) {
            case REACHABLE -> Check.of("Identity provider reachable", Kind.HEALTH, true, "The identity provider's metadata answered");
            case UNREACHABLE -> Check.of("Identity provider reachable", Kind.HEALTH, false,
                "The identity provider did not answer: people cannot sign in (service-account API keys still work)");
            // Not proven either way, so it is listed as a note and does not declare an outage.
            case UNCONFIRMED -> Check.of("Identity provider reachable", Kind.ADVISORY, false,
                "Not confirmed yet: the identity provider is being checked right now");
        };
    }
}
