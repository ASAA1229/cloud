package com.asaa.cloud.provisioning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.asaa.cloud.provisioning.ProviderAdapter.Outcome;
import com.asaa.cloud.provisioning.RetryPolicy.Action;

class RetryPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final Instant DEADLINE = NOW.plus(Duration.ofMinutes(10));
    private static final Duration BACKOFF = Duration.ofSeconds(4);

    private static RetryPolicy.Decision decide(Outcome outcome, int attempts, boolean cancel, Instant deadline) {
        return RetryPolicy.decide(outcome, attempts, 3, cancel, NOW, deadline, BACKOFF);
    }

    @Test
    void successSucceedsEvenIfCancelArrivedTooLate() {
        assertEquals(Action.SUCCEED, decide(Outcome.ok("x"), 1, false, DEADLINE).action());
        assertNull(decide(Outcome.ok("x"), 1, false, DEADLINE).reason());
        var late = decide(Outcome.ok("x"), 1, true, DEADLINE);
        assertEquals(Action.SUCCEED, late.action());
        assertTrue(late.reason().contains("Cancellation arrived after"));
    }

    @Test
    void temporaryFailureIsRetriedWithBackoff() {
        var d = decide(Outcome.retryLater("busy"), 1, false, DEADLINE);
        assertEquals(Action.RETRY, d.action());
        assertEquals(NOW.plus(BACKOFF), d.retryAt());
        assertEquals("busy", d.reason());
    }

    @Test
    void permanentFailureIsNotRetried() {
        assertEquals(Action.FAIL, decide(Outcome.failed("refused"), 1, false, DEADLINE).action());
    }

    @Test
    void attemptsAreBounded() {
        var d = decide(Outcome.retryLater("busy"), 3, false, DEADLINE);
        assertEquals(Action.FAIL, d.action());
        assertTrue(d.reason().contains("gave up after 3 attempts"));
    }

    @Test
    void noRetryIsScheduledPastTheDeadline() {
        var d = decide(Outcome.retryLater("busy"), 1, false, NOW.plusSeconds(2));
        assertEquals(Action.FAIL, d.action());
        assertTrue(d.reason().contains("deadline"));
    }

    @Test
    void workInProgressWaitsWithoutUsingUpAttemptsUntilTheDeadline() {
        assertEquals(Action.WAIT, decide(Outcome.inProgress("starting"), 3, false, DEADLINE).action());
        assertEquals(Action.FAIL, decide(Outcome.inProgress("starting"), 1, false, NOW.plusSeconds(2)).action());
        assertEquals(Action.CANCEL, decide(Outcome.inProgress("starting"), 1, true, DEADLINE).action());
    }

    @Test
    void cancelWinsOverRetry() {
        assertEquals(Action.CANCEL, decide(Outcome.retryLater("busy"), 1, true, DEADLINE).action());
        assertEquals(Action.CANCEL, decide(Outcome.failed("refused"), 1, true, DEADLINE).action());
    }
}
