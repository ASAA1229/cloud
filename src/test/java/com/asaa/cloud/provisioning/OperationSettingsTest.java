package com.asaa.cloud.provisioning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class OperationSettingsTest {

    private static OperationSettings settings(int maxAttempts, Duration callTimeout) {
        return new OperationSettings(true, maxAttempts, callTimeout, Duration.ofMinutes(15), Duration.ofSeconds(2),
            Duration.ofSeconds(30), 10, Duration.ofMinutes(10), Duration.ofHours(24));
    }

    @Test
    void triesForCapacityAreAboutTenMinutesApartButNotInStep() {
        OperationSettings s = settings(5, Duration.ofSeconds(30));
        var delays = java.util.stream.Stream.generate(s::capacityDelay).limit(200).toList();
        delays.forEach(d -> assertTrue(d.compareTo(Duration.ofMinutes(8)) >= 0 && d.compareTo(Duration.ofMinutes(12)) <= 0, d.toString()));
        assertTrue(delays.stream().distinct().count() > 100);
    }

    @Test
    void backoffDoublesAndIsCapped() {
        OperationSettings s = settings(5, Duration.ofSeconds(30));
        assertEquals(Duration.ofSeconds(2), s.backoff(1));
        assertEquals(Duration.ofSeconds(4), s.backoff(2));
        assertEquals(Duration.ofSeconds(16), s.backoff(4));
        assertEquals(Duration.ofSeconds(30), s.backoff(5));
        assertEquals(Duration.ofSeconds(30), s.backoff(1000));
    }

    @Test
    void leaseOutlivesTheProviderCall() {
        assertEquals(Duration.ofSeconds(60), settings(5, Duration.ofSeconds(30)).lease());
    }

    @Test
    void nonsenseSettingsAreRejectedAtStartup() {
        assertThrows(IllegalArgumentException.class, () -> settings(0, Duration.ofSeconds(30)));
        assertThrows(IllegalArgumentException.class, () -> settings(3, Duration.ZERO));
    }
}
