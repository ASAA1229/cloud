package com.asaa.cloud.provisioning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.asaa.cloud.provisioning.ProviderAdapter.Outcome;
import com.asaa.cloud.provisioning.ProviderAdapter.Obstacle;
import com.asaa.cloud.provisioning.RetryPolicy.Action;
import com.asaa.cloud.provisioning.RetryPolicy.CapacityWait;

class RetryPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");
    private static final Instant DEADLINE = NOW.plus(Duration.ofMinutes(10));
    private static final Duration BACKOFF = Duration.ofSeconds(4);

    private static RetryPolicy.Decision decide(Outcome outcome, int attempts, boolean cancel, Instant deadline) {
        return RetryPolicy.decide(outcome, attempts, 3, cancel, NOW, deadline, BACKOFF, CapacityWait.NONE);
    }

    private static final Duration PAUSE = Duration.ofMinutes(10);
    private static final Outcome NO_CAPACITY = Outcome.retryLater("nothing free", Obstacle.NO_CAPACITY, null);

    private static RetryPolicy.Decision whileWaiting(Outcome outcome, int attempts, Instant until) {
        return RetryPolicy.decide(outcome, attempts, 3, false, NOW, until, BACKOFF, new CapacityWait(true, true, until, PAUSE, "nothing free"));
    }

    @Test
    void aCreateWithoutCapacityWaitsLongerThanItsDeadlineAndAttempts() {
        var d = RetryPolicy.decide(NO_CAPACITY, 3, 3, false, NOW, NOW.plusSeconds(1), BACKOFF,
            new CapacityWait(true, false, NOW.plus(Duration.ofHours(24)), PAUSE, null));
        assertEquals(Action.WAIT_FOR_CAPACITY, d.action());
        assertEquals(NOW.plus(PAUSE), d.retryAt());
        assertEquals("nothing free", d.reason());
    }

    @Test
    void onlyACreateWaitsForCapacity() {
        assertEquals(Action.RETRY, decide(NO_CAPACITY, 1, false, DEADLINE).action());
        assertEquals(Action.FAIL, decide(NO_CAPACITY, 3, false, DEADLINE).action());
    }

    @Test
    void aRateLimitWhileWaitingKeepsWaitingAndTheRealCause() {
        Instant until = NOW.plus(Duration.ofHours(20));
        var d = whileWaiting(Outcome.retryLater("slow down", Obstacle.RATE_LIMITED, Duration.ofMinutes(30)), 1, until);
        assertEquals(Action.WAIT_FOR_CAPACITY, d.action());
        assertEquals(NOW.plus(Duration.ofMinutes(30)), d.retryAt());
        assertEquals("nothing free", d.reason());
    }

    @Test
    void aRateLimitWithoutAWaitUsesTheQuickAttempts() {
        var d = RetryPolicy.decide(Outcome.retryLater("slow down", Obstacle.RATE_LIMITED, Duration.ofSeconds(60)), 1, 3, false, NOW,
            DEADLINE, BACKOFF, new CapacityWait(true, false, DEADLINE, PAUSE, null));
        assertEquals(Action.RETRY, d.action());
        assertEquals(NOW.plusSeconds(60), d.retryAt());
    }

    @Test
    void anOutageWhileWaitingIsRetriedQuicklyFirstAndThenWaitedOut() {
        Instant until = NOW.plus(Duration.ofHours(20));
        assertEquals(Action.RETRY, whileWaiting(Outcome.retryLater("down"), 1, until).action());
        var d = whileWaiting(Outcome.retryLater("down"), 3, until);
        assertEquals(Action.WAIT_FOR_CAPACITY, d.action());
        assertEquals("nothing free", d.reason());
        assertEquals(Action.FAIL, whileWaiting(Outcome.failed("refused"), 1, until).action());
    }

    /** Such a call may have launched the machine, so the end of the wait is left to the worker, which looks for it. */
    @Test
    void aCallThatRanOutOfTimeNeverEndsAWait() {
        assertEquals(Action.WAIT, whileWaiting(Outcome.outOfTime("slow"), 3, NOW.plusSeconds(2)).action());
        assertEquals(Action.FAIL, whileWaiting(Outcome.inProgress("starting"), 3, NOW.plusSeconds(2)).action());
        assertEquals(Action.FAIL, decide(Outcome.outOfTime("slow"), 1, false, NOW.plusSeconds(2)).action());
    }

    @Test
    void theWaitEndsWithItsRealCause() {
        var d = whileWaiting(Outcome.retryLater("slow down", Obstacle.RATE_LIMITED, null), 1, NOW.plusSeconds(60));
        assertEquals(Action.FAIL, d.action());
        assertTrue(d.reason().startsWith("nothing free"));
        assertTrue(!d.reason().contains("slow down"));
    }

    @Test
    void aFinalFailureLeadsWithTheFirstCause() {
        var d = RetryPolicy.decide(Outcome.retryLater("slow down", Obstacle.RATE_LIMITED, null), 3, 3, false, NOW, DEADLINE, BACKOFF,
            new CapacityWait(true, false, DEADLINE, PAUSE, "the server broke"));
        assertEquals("the server broke (gave up after 3 attempts; last answer: slow down)", d.reason());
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
