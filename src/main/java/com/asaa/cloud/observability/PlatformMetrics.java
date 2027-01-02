package com.asaa.cloud.observability;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import com.asaa.cloud.rowsecurity.PlatformPath;
import com.asaa.cloud.rowsecurity.RowSecurity;

/**
 * Application metrics (OBS-03), on top of the HTTP, JVM and connection-pool metrics Spring Boot already records.
 * Tags are low-cardinality only (kind, outcome, state): never organization, user or resource ids.
 * Events inside a transaction are counted after it commits, so a rolled-back change is never counted.
 */
@Component
public class PlatformMetrics {

    private final MeterRegistry registry;

    public PlatformMetrics(MeterRegistry registry, JdbcClient jdbc, RowSecurity rowSecurity) {
        this.registry = registry;
        for (String state : new String[] {"PENDING", "RUNNING"}) {
            Gauge.builder("asaa.provisioning.operations.active", () -> rowSecurity.platform(PlatformPath.OPERATION_METRICS,
                    () -> jdbc.sql("SELECT count(*) FROM resource_operation WHERE state = :state")
                        .param("state", state).query(Long.class).single()))
                .description("Provisioning operations waiting for or being processed by a worker")
                .tag("state", state.toLowerCase(Locale.ROOT))
                .register(registry);
        }
    }

    /** An operation reached SUCCEEDED, FAILED or CANCELLED. */
    public void operationFinished(String kind, String outcome, Instant createdAt, Instant finishedAt) {
        afterCommit(() -> {
            // Duration first: whoever sees the counter move also sees the duration.
            if (createdAt != null && finishedAt != null && !finishedAt.isBefore(createdAt)) {
                Timer.builder("asaa.provisioning.operation.duration")
                    .description("Time from queueing an operation to its final state")
                    .tag("kind", kind.toLowerCase(Locale.ROOT)).tag("outcome", outcome.toLowerCase(Locale.ROOT))
                    .register(registry).record(Duration.between(createdAt, finishedAt));
            }
            Counter.builder("asaa.provisioning.operations.finished")
                .description("Provisioning operations that reached a final state")
                .tag("kind", kind.toLowerCase(Locale.ROOT)).tag("outcome", outcome.toLowerCase(Locale.ROOT))
                .register(registry).increment();
        });
    }

    /** A provider call failed and the operation was scheduled for another attempt. */
    public void operationRetried(String kind) {
        afterCommit(() -> Counter.builder("asaa.provisioning.operation.retries")
            .description("Provider attempts that failed and were scheduled again")
            .tag("kind", kind.toLowerCase(Locale.ROOT)).register(registry).increment());
    }

    /** An API key was presented: accepted or rejected (any reason; the reason is not a tag, so it cannot be probed). */
    public void apiKeyAuthentication(boolean accepted) {
        Counter.builder("asaa.auth.api_key.attempts")
            .description("API key authentication attempts")
            .tag("outcome", accepted ? "accepted" : "rejected").register(registry).increment();
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }
}
