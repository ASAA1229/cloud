package com.asaa.cloud.provisioning;

import java.time.Duration;
import java.time.Instant;

/**
 * What happens to an operation after one provider attempt. Pure function, so every branch is unit tested.
 */
final class RetryPolicy {

    enum Action { SUCCEED, RETRY, WAIT, FAIL, CANCEL }

    record Decision(Action action, Instant retryAt, String reason) {
    }

    private RetryPolicy() {
    }

    static Decision decide(ProviderAdapter.Outcome outcome, int attempts, int maxAttempts, boolean cancelRequested,
                           Instant now, Instant deadline, Duration backoff) {
        if (outcome.succeeded()) {
            return new Decision(Action.SUCCEED, null,
                cancelRequested ? "Cancellation arrived after the provider had already completed the operation" : null);
        }
        String reason = outcome.failureReason() == null ? "Provider failure" : outcome.failureReason();
        if (cancelRequested) {
            return new Decision(Action.CANCEL, null, "Cancelled by request; last attempt: " + reason);
        }
        if (!outcome.retryable()) {
            return new Decision(Action.FAIL, null, reason);
        }
        if (outcome.inProgress()) {
            Instant next = now.plus(backoff);
            return next.isAfter(deadline)
                ? new Decision(Action.FAIL, null, reason + " (operation deadline reached)")
                : new Decision(Action.WAIT, next, reason);
        }
        if (attempts >= maxAttempts) {
            return new Decision(Action.FAIL, null, reason + " (gave up after " + attempts + " attempts)");
        }
        Instant retryAt = now.plus(backoff);
        if (retryAt.isAfter(deadline)) {
            return new Decision(Action.FAIL, null, reason + " (operation deadline reached)");
        }
        return new Decision(Action.RETRY, retryAt, reason);
    }
}
