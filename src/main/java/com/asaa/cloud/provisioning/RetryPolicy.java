package com.asaa.cloud.provisioning;

import java.time.Duration;
import java.time.Instant;

/**
 * What happens to an operation after one provider attempt. Pure function, so every branch is unit tested.
 */
final class RetryPolicy {

    enum Action { SUCCEED, RETRY, WAIT, WAIT_FOR_CAPACITY, FAIL, CANCEL }

    record Decision(Action action, Instant retryAt, String reason) {
    }

    /**
     * How far waiting for free capacity has come.
     *
     * @param allowed    only a create may wait; every other operation keeps its few quick attempts
     * @param waiting    the last attempts met no capacity
     * @param until      end of the whole wait
     * @param delay      pause before the next attempt
     * @param firstError the first real failure of this operation, or null
     */
    record CapacityWait(boolean allowed, boolean waiting, Instant until, Duration delay, String firstError) {
        static final CapacityWait NONE = new CapacityWait(false, false, Instant.MAX, Duration.ZERO, null);
    }

    private RetryPolicy() {
    }

    static Decision decide(ProviderAdapter.Outcome outcome, int attempts, int maxAttempts, boolean cancelRequested,
                           Instant now, Instant deadline, Duration backoff, CapacityWait wait) {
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
            // A slow call during a wait may have launched the machine: the worker looks for it once the wait is over.
            boolean unknown = wait.waiting() && !outcome.accepted();
            return next.isAfter(deadline) && !unknown
                ? new Decision(Action.FAIL, null, reason + " (operation deadline reached)")
                : new Decision(Action.WAIT, next, reason);
        }
        boolean noCapacity = outcome.obstacle() == ProviderAdapter.Obstacle.NO_CAPACITY;
        boolean rateLimited = outcome.obstacle() == ProviderAdapter.Obstacle.RATE_LIMITED;
        // A wait of hours must survive a short outage, so used-up quick attempts lead back to waiting, not to a failure.
        if (wait.allowed() && (noCapacity || wait.waiting() && (rateLimited || attempts >= maxAttempts))) {
            String cause = noCapacity || wait.firstError() == null ? reason : wait.firstError();
            Instant next = now.plus(longer(wait.delay(), outcome.retryAfter()));
            return next.isAfter(wait.until()) ? new Decision(Action.FAIL, null, capacityWaitOver(cause))
                : new Decision(Action.WAIT_FOR_CAPACITY, next, cause);
        }
        if (attempts >= maxAttempts) {
            return new Decision(Action.FAIL, null, cause(wait.firstError(), reason, "gave up after " + attempts + " attempts"));
        }
        Instant retryAt = now.plus(longer(backoff, outcome.retryAfter()));
        if (retryAt.isAfter(deadline)) {
            return new Decision(Action.FAIL, null, cause(wait.firstError(), reason, "operation deadline reached"));
        }
        return new Decision(Action.RETRY, retryAt, reason);
    }

    static String capacityWaitOver(String cause) {
        return cause + " (none became free while ASAA Cloud kept trying). Delete this one and try again later";
    }

    /** The first real failure leads: a later answer is often only "too many requests". */
    private static String cause(String first, String last, String end) {
        return first == null || first.equals(last) ? last + " (" + end + ")"
            : first + " (" + end + "; last answer: " + last + ")";
    }

    private static Duration longer(Duration a, Duration b) {
        return b != null && b.compareTo(a) > 0 ? b : a;
    }
}
