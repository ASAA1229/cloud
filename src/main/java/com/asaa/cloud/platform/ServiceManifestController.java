package com.asaa.cloud.platform;

import java.sql.Connection;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * ASAA ecosystem service manifest (contracts/asaa-ecosystem/v1/service-manifest.schema.json), served unauthenticated at
 * GET /.well-known/asaa-service so the ASAA operations view and sibling projects can discover this service. It lists this
 * service in the shared registry (contracts/asaa-ecosystem/v1/ecosystem-registry.json, project CLOUD).
 * Secret-free: only fixed identifiers, validated build values and check states; never URLs, hosts or connection details.
 */
@Tag(name = "Platform")
@RestController
public class ServiceManifestController {

    public static final String SERVICE_ID = "asaa-cloud-console";
    public static final String PROJECT = "CLOUD";
    static final String FALLBACK_VERSION = "0.1.0-SNAPSHOT";
    static final Set<String> ENVIRONMENTS = Set.of("development", "test", "staging", "production", "local-prod");
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{7,40}");
    private static final Pattern VERSION_UNSAFE = Pattern.compile("[^A-Za-z0-9._+~-]");
    private static final long DATABASE_CHECK_TTL_SECONDS = 15;

    private final ObjectProvider<DataSource> dataSource;
    private final String version;
    private final String commit;
    private final String environment;
    private volatile Instant databaseCheckedAt = Instant.EPOCH;
    private volatile String databaseState = "disabled";

    public ServiceManifestController(ObjectProvider<DataSource> dataSource,
                                     ObjectProvider<BuildProperties> buildProperties,
                                     @Value("${ASAA_CLOUD_BUILD_COMMIT:}") String buildCommit,
                                     // Render puts the deployed commit in the environment of a running service
                                     @Value("${RENDER_GIT_COMMIT:}") String renderCommit,
                                     @Value("${ASAA_CLOUD_ENVIRONMENT:development}") String environment) {
        this.dataSource = dataSource;
        BuildProperties build = buildProperties.getIfAvailable();
        this.version = sanitizeVersion(build != null ? build.getVersion() : null);
        String built = validCommit(buildCommit);
        this.commit = built != null ? built : validCommit(renderCommit);
        this.environment = validEnvironment(environment);
    }

    static String sanitizeVersion(String raw) {
        String cleaned = raw == null ? "" : VERSION_UNSAFE.matcher(raw).replaceAll("");
        cleaned = cleaned.length() > 64 ? cleaned.substring(0, 64) : cleaned;
        return cleaned.isEmpty() ? FALLBACK_VERSION : cleaned;
    }

    static String validCommit(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase();
        return COMMIT.matcher(value).matches() ? value : null;
    }

    static String validEnvironment(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase();
        return ENVIRONMENTS.contains(value) ? value : "development";
    }

    @Operation(operationId = "getServiceManifest", summary = "ASAA ecosystem service manifest (contracts/asaa-ecosystem/v1)")
    @GetMapping(value = "/.well-known/asaa-service", produces = "application/json")
    public ResponseEntity<Map<String, Object>> manifest() {
        String database = databaseState();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("schema", "asaa.service-manifest.v1");
        body.put("service", SERVICE_ID);
        body.put("project", PROJECT);
        body.put("version", version);
        body.put("commit", commit);
        body.put("environment", environment);
        body.put("status", "down".equals(database) ? "degraded" : "ok");
        body.put("checkedAt", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        body.put("checks", Map.of("database", database));
        body.put("capabilities", List.of("cloud.console", "cloud.tenancy", "cloud.audit"));
        body.put("contracts", Map.of("serviceManifest", "v1"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    /** Cached briefly so an unauthenticated caller cannot turn the manifest into a database load generator. */
    private String databaseState() {
        DataSource ds = dataSource.getIfAvailable();
        if (ds == null) {
            return "disabled";
        }
        Instant now = Instant.now();
        if (now.isBefore(databaseCheckedAt.plusSeconds(DATABASE_CHECK_TTL_SECONDS))) {
            return databaseState;
        }
        String state;
        try (Connection connection = ds.getConnection()) {
            state = connection.isValid(1) ? "ok" : "down";
        } catch (Exception e) {
            state = "down";
        }
        databaseState = state;
        databaseCheckedAt = now;
        return state;
    }
}
