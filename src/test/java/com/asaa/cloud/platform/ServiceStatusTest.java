package com.asaa.cloud.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.asaa.cloud.platform.ServiceStatus.Check;
import com.asaa.cloud.platform.ServiceStatus.Kind;

class ServiceStatusTest {

    private static Check pass(Kind kind) {
        return Check.of(kind.name(), kind, true, "ok");
    }

    private static Check fail(Kind kind) {
        return Check.of(kind.name(), kind, false, "no");
    }

    @Test
    void operationalOnlyWhenEveryNonAdvisoryCheckPasses() {
        assertEquals(ServiceStatus.OPERATIONAL, ServiceStatus.decide(List.of(pass(Kind.IMPLEMENTATION), pass(Kind.DEPENDENCY),
            pass(Kind.CONFIGURATION), pass(Kind.HEALTH), fail(Kind.ADVISORY))));
        assertEquals(ServiceStatus.DEGRADED, ServiceStatus.decide(List.of(pass(Kind.IMPLEMENTATION), pass(Kind.DEPENDENCY),
            pass(Kind.CONFIGURATION), fail(Kind.HEALTH))));
    }

    @Test
    void precedenceIsImplementationThenDependencyThenConfigurationThenHealth() {
        assertEquals(ServiceStatus.PLANNED, ServiceStatus.decide(List.of(fail(Kind.IMPLEMENTATION), fail(Kind.DEPENDENCY))));
        assertEquals(ServiceStatus.UNAVAILABLE, ServiceStatus.decide(List.of(pass(Kind.IMPLEMENTATION), fail(Kind.DEPENDENCY),
            fail(Kind.CONFIGURATION), fail(Kind.HEALTH))));
        assertEquals(ServiceStatus.CONFIGURATION_REQUIRED, ServiceStatus.decide(List.of(pass(Kind.IMPLEMENTATION),
            pass(Kind.DEPENDENCY), fail(Kind.CONFIGURATION), fail(Kind.HEALTH))));
    }

    @Test
    void noChecksMeansNothingIsImplemented() {
        assertEquals(ServiceStatus.PLANNED, ServiceStatus.decide(List.of()));
        assertEquals("configuration_required", ServiceStatus.CONFIGURATION_REQUIRED.wire());
    }
}
