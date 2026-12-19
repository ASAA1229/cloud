package com.asaa.cloud.platform;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@Tag(name = "Platform")
@RestController
@RequestMapping("/api/v1/platform")
public class PlatformOverviewController {

    @Operation(operationId = "getPlatformOverview", summary = "Public overview of the platform and its services")
    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return Map.of(
            "platform", "ASAA Cloud",
            "release", "0.1.0-SNAPSHOT",
            "stage", "foundation",
            "environment", "local-development",
            "generatedAt", Instant.now().toString(),
            "services", List.of(
                Map.of("id", "identity", "name", "Identity & Access", "status", "planned"),
                Map.of("id", "compute", "name", "Compute", "status", "planned"),
                Map.of("id", "storage", "name", "Object Storage", "status", "planned"),
                Map.of("id", "network", "name", "Networking", "status", "planned"),
                Map.of("id", "observability", "name", "Monitoring", "status", "foundation")
            )
        );
    }
}
