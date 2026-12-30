package com.asaa.cloud.platform;

import java.time.Instant;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Public overview of the platform. Each service's status is computed by {@link ServiceStatusService} from real checks
 * (implementation, configuration, database, provider, health), not set by hand.
 */
@Tag(name = "Platform")
@RestController
@RequestMapping("/api/v1/platform")
public class PlatformOverviewController {

    private final ServiceStatusService statuses;
    private final String environment;

    /** Render sets RENDER=true in every service it runs, so the hosted copy is recognised without a setting of ours. */
    PlatformOverviewController(ServiceStatusService statuses, @Value("${RENDER:}") String render) {
        this.statuses = statuses;
        this.environment = "true".equalsIgnoreCase(render.trim()) ? "hosted-preview" : "local-development";
    }

    @Operation(operationId = "getPlatformOverview",
        summary = "Public overview of the platform and the computed status of each service")
    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return Map.of(
            "platform", "ASAA Cloud",
            "release", "0.1.0-SNAPSHOT",
            "stage", "foundation",
            "environment", environment,
            "generatedAt", Instant.now().toString(),
            "services", statuses.services()
        );
    }
}
