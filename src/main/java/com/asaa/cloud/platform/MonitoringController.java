package com.asaa.cloud.platform;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

/**
 * Monitoring view for signed-in users: the computed service statuses plus live figures read from this instance's
 * metrics registry (since it started). Values that are not recorded are null, never estimated. Figures are platform
 * aggregates with low-cardinality tags only (method, URI template, status), never tenant or user ids.
 */
@Tag(name = "Platform")
@RestController
@RequestMapping("/api/v1/platform")
public class MonitoringController {

    static final int TOP_ENDPOINTS = 10;

    private final ServiceStatusService statuses;
    private final ObjectProvider<MeterRegistry> meters;

    MonitoringController(ServiceStatusService statuses, ObjectProvider<MeterRegistry> meters) {
        this.statuses = statuses;
        this.meters = meters;
    }

    public record HttpSummary(long requests, long clientErrors, long serverErrors, Double serverErrorRate, Double meanMs,
                              Double maxMs) {
    }

    public record EndpointStats(String method, String uri, long requests, long serverErrors, double meanMs, double maxMs) {
    }

    public record OperationStats(Long pending, Long running, Map<String, Long> finished, Long retries) {
    }

    public record RuntimeResources(Long uptimeSeconds, Long databaseConnectionsActive, Long databaseConnectionsMax,
                            Long heapUsedBytes, Long heapMaxBytes) {
    }

    public record Monitoring(Instant generatedAt, List<ServiceStatusService.ServiceView> services, HttpSummary http,
                             List<EndpointStats> endpoints, OperationStats operations, RuntimeResources resources) {
    }

    @Operation(operationId = "getMonitoring",
        summary = "Service statuses and live API, operation and resource metrics of this instance (any signed-in user)")
    @GetMapping("/monitoring")
    public Monitoring monitoring() {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry == null) {
            return new Monitoring(Instant.now(), statuses.services(), null, List.of(), null, null);
        }
        return new Monitoring(Instant.now(), statuses.services(), http(registry), endpoints(registry),
            operations(registry), resources(registry));
    }

    private static HttpSummary http(MeterRegistry registry) {
        long count = 0;
        long client = 0;
        long server = 0;
        double totalMs = 0;
        double maxMs = 0;
        for (Timer timer : registry.find("http.server.requests").timers()) {
            long n = timer.count();
            count += n;
            String status = timer.getId().getTag("status");
            if (status != null && status.startsWith("4")) client += n;
            if (status != null && status.startsWith("5")) server += n;
            totalMs += timer.totalTime(TimeUnit.MILLISECONDS);
            maxMs = Math.max(maxMs, timer.max(TimeUnit.MILLISECONDS));
        }
        if (count == 0) {
            return new HttpSummary(0, 0, 0, null, null, null);
        }
        return new HttpSummary(count, client, server, (double) server / count, totalMs / count, maxMs);
    }

    private static List<EndpointStats> endpoints(MeterRegistry registry) {
        Map<String, long[]> counts = new LinkedHashMap<>();
        Map<String, double[]> times = new LinkedHashMap<>();
        for (Timer timer : registry.find("http.server.requests").timers()) {
            String method = timer.getId().getTag("method");
            String uri = timer.getId().getTag("uri");
            String key = method + " " + uri;
            long[] c = counts.computeIfAbsent(key, k -> new long[2]);
            double[] t = times.computeIfAbsent(key, k -> new double[2]);
            c[0] += timer.count();
            String status = timer.getId().getTag("status");
            if (status != null && status.startsWith("5")) c[1] += timer.count();
            t[0] += timer.totalTime(TimeUnit.MILLISECONDS);
            t[1] = Math.max(t[1], timer.max(TimeUnit.MILLISECONDS));
        }
        List<EndpointStats> stats = new ArrayList<>();
        counts.forEach((key, c) -> {
            if (c[0] == 0) return;
            int space = key.indexOf(' ');
            double[] t = times.get(key);
            stats.add(new EndpointStats(key.substring(0, space), key.substring(space + 1), c[0], c[1], t[0] / c[0], t[1]));
        });
        stats.sort(Comparator.comparingLong(EndpointStats::requests).reversed());
        return stats.size() > TOP_ENDPOINTS ? List.copyOf(stats.subList(0, TOP_ENDPOINTS)) : stats;
    }

    private static OperationStats operations(MeterRegistry registry) {
        Map<String, Long> finished = new LinkedHashMap<>();
        registry.find("asaa.provisioning.operations.finished").counters().forEach(c ->
            finished.merge(c.getId().getTag("kind") + "." + c.getId().getTag("outcome"), (long) c.count(), Long::sum));
        Double retries = registry.find("asaa.provisioning.operation.retries").counters().stream()
            .map(c -> c.count()).reduce(Double::sum).orElse(null);
        return new OperationStats(gauge(registry, "asaa.provisioning.operations.active", "state", "pending"),
            gauge(registry, "asaa.provisioning.operations.active", "state", "running"), finished,
            retries == null ? null : retries.longValue());
    }

    private static RuntimeResources resources(MeterRegistry registry) {
        return new RuntimeResources(gauge(registry, "process.uptime", null, null),
            gauge(registry, "hikaricp.connections.active", null, null),
            gauge(registry, "hikaricp.connections.max", null, null),
            sum(registry, "jvm.memory.used", "area", "heap"),
            sum(registry, "jvm.memory.max", "area", "heap"));
    }

    private static Long gauge(MeterRegistry registry, String name, String tag, String value) {
        var search = registry.find(name);
        if (tag != null) {
            search = search.tag(tag, value);
        }
        var timeGauge = search.timeGauge();
        if (timeGauge != null) {
            return (long) timeGauge.value(TimeUnit.SECONDS);
        }
        Gauge gauge = search.gauge();
        if (gauge == null || Double.isNaN(gauge.value())) {
            return null;
        }
        return (long) gauge.value();
    }

    private static Long sum(MeterRegistry registry, String name, String tag, String value) {
        double total = 0;
        boolean any = false;
        for (Gauge gauge : registry.find(name).tag(tag, value).gauges()) {
            double v = gauge.value();
            if (!Double.isNaN(v) && v >= 0) {
                total += v;
                any = true;
            }
        }
        return any ? (long) total : null;
    }
}
