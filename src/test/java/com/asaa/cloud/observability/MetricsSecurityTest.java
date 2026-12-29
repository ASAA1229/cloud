package com.asaa.cloud.observability;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class MetricsSecurityTest {

    @Test
    void aShortScrapeTokenStopsStartup() {
        assertThatThrownBy(() -> new MetricsSecurity().metricsFilterChain(null, "too-short"))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("at least 32");
    }
}
