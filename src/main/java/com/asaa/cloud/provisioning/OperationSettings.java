package com.asaa.cloud.provisioning;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Tuning for asynchronous operations; see asaa.cloud.provisioning.operations in application.yml. */
@Component
public class OperationSettings {

    final boolean workerEnabled;
    final int maxAttempts;
    final Duration callTimeout;
    final Duration deadline;
    final Duration backoffBase;
    final Duration backoffMax;
    final int batchSize;
    private final Duration capacityRetry;
    final Duration capacityWait;

    OperationSettings(@Value("${asaa.cloud.provisioning.operations.worker-enabled:true}") boolean workerEnabled,
                      @Value("${asaa.cloud.provisioning.operations.max-attempts:5}") int maxAttempts,
                      @Value("${asaa.cloud.provisioning.operations.call-timeout:PT30S}") Duration callTimeout,
                      @Value("${asaa.cloud.provisioning.operations.deadline:PT15M}") Duration deadline,
                      @Value("${asaa.cloud.provisioning.operations.backoff-base:PT2S}") Duration backoffBase,
                      @Value("${asaa.cloud.provisioning.operations.backoff-max:PT2M}") Duration backoffMax,
                      @Value("${asaa.cloud.provisioning.operations.batch-size:10}") int batchSize,
                      @Value("${asaa.cloud.provisioning.operations.capacity-retry:PT10M}") Duration capacityRetry,
                      @Value("${asaa.cloud.provisioning.operations.capacity-wait:PT24H}") Duration capacityWait) {
        if (maxAttempts < 1 || batchSize < 1 || callTimeout.isNegative() || callTimeout.isZero()
                || capacityRetry.isNegative() || capacityRetry.isZero() || capacityWait.isNegative()) {
            throw new IllegalArgumentException("Invalid asaa.cloud.provisioning.operations settings");
        }
        this.workerEnabled = workerEnabled;
        this.maxAttempts = maxAttempts;
        this.callTimeout = callTimeout;
        this.deadline = deadline;
        this.backoffBase = backoffBase;
        this.backoffMax = backoffMax;
        this.batchSize = batchSize;
        this.capacityRetry = capacityRetry;
        this.capacityWait = capacityWait;
    }

    /** Exponential backoff: base, 2x base, 4x base ... capped at backoffMax. {@code attempt} starts at 1. */
    Duration backoff(int attempt) {
        long factor = 1L << Math.min(Math.max(attempt - 1, 0), 20);
        Duration d = backoffBase.multipliedBy(factor);
        return d.compareTo(backoffMax) > 0 ? backoffMax : d;
    }

    /** Pause before asking a provider again whether work it accepted has finished. */
    Duration waitDelay() {
        return backoff(3);
    }

    /** Pause before asking again for capacity the provider did not have: the setting, up to a fifth shorter or longer. */
    Duration capacityDelay() {
        return Duration.ofMillis((long) (capacityRetry.toMillis() * ThreadLocalRandom.current().nextDouble(0.8, 1.2)));
    }

    /** A worker lease outlives the provider call, so an expired lease means the worker is gone. */
    Duration lease() {
        return callTimeout.plusSeconds(30);
    }
}
