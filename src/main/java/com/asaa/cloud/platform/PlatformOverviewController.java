package com.asaa.cloud.platform;

import java.time.Instant;
import java.util.Map;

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

    PlatformOverviewController(ServiceStatusService statuses) {
        this.statuses = statuses;
    }

    @Operation(operationId = "getPlatformOverview",
        summary = "Public overview of the platform and the computed status of each service")
    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return Map.of(
            "platform", "ASAA Cloud",
            "release", "0.1.0-SNAPSHOT",
            "stage", "foundation",
            "environment", "local-development",
            "generatedAt", Instant.now().toString(),
            "services", statuses.services()
        );
    }
}
