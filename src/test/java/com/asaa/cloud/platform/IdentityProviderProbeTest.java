package com.asaa.cloud.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.asaa.cloud.platform.IdentityProviderProbe.Result;
import com.asaa.cloud.platform.IdentityProviderProbe.Timing;
import com.sun.net.httpserver.HttpServer;

class IdentityProviderProbeTest {

    private final AtomicInteger requests = new AtomicInteger();
    private volatile int status = 200;
    private volatile long delayMs;
    private volatile int failFirst;
    private volatile boolean stallBody;
    private HttpServer server;

    @BeforeEach
    void provider() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", exchange -> {
            int answer = requests.incrementAndGet() <= failFirst ? 503 : status;
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (stallBody) {
                exchange.sendResponseHeaders(answer, 100);
                exchange.getResponseBody().write('x');
                exchange.getResponseBody().flush();
                return; // the other 99 bytes never come, and the connection stays open
            }
            exchange.sendResponseHeaders(answer, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private IdentityProviderProbe probe(int waitMs, int recheckMs, int reachableMs) {
        return new IdentityProviderProbe("http://localhost:" + server.getAddress().getPort() + "/",
            new Timing(Duration.ofSeconds(10), Duration.ofMillis(waitMs), Duration.ofMillis(recheckMs), Duration.ofMillis(reachableMs), Duration.ofMillis(100)));
    }

    private static void eventually(IdentityProviderProbe probe, Result expected) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (probe.check() == expected) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("never " + expected);
    }

    @Test
    void anAnswerIsRemembered() {
        IdentityProviderProbe probe = probe(5000, 100, 60_000);
        assertThat(probe.check()).isEqualTo(Result.REACHABLE);
        assertThat(probe.check()).isEqualTo(Result.REACHABLE);
        assertThat(requests).hasValue(1);
    }

    /** The false alarm after a restart: the first connection of a cold server is slow, the provider is fine. */
    @Test
    void aSlowFirstAnswerIsNotAnOutageAndDoesNotHoldUpThePage() throws Exception {
        delayMs = 1500;
        IdentityProviderProbe probe = probe(100, 100, 60_000);
        Instant start = Instant.now();
        assertThat(probe.check()).isEqualTo(Result.UNCONFIRMED);
        assertThat(Duration.between(start, Instant.now())).isLessThan(Duration.ofMillis(1200));
        eventually(probe, Result.REACHABLE);
        assertThat(requests).hasValue(1);
    }

    @Test
    void oneFailureIsCheckedAgainBeforeItCounts() throws Exception {
        failFirst = 1;
        IdentityProviderProbe probe = probe(50, 1000, 60_000);
        assertThat(probe.check()).isEqualTo(Result.UNCONFIRMED);
        eventually(probe, Result.REACHABLE);
        assertThat(requests).hasValue(2);
    }

    @Test
    void aRealOutageIsReportedAndClearsSoonAfterItEnds() throws Exception {
        IdentityProviderProbe probe = probe(5000, 50, 100);
        assertThat(probe.check()).isEqualTo(Result.REACHABLE);
        Thread.sleep(150);
        status = 500;
        assertThat(probe.check()).isEqualTo(Result.UNREACHABLE);
        status = 200;
        eventually(probe, Result.REACHABLE);
    }

    /** The headers say 200, but the answer never ends: an outage, and the next question is still asked. */
    @Test
    void anAnswerThatStallsIsAnOutageAndDoesNotBlockTheNextCheck() throws Exception {
        stallBody = true;
        IdentityProviderProbe probe = new IdentityProviderProbe("http://localhost:" + server.getAddress().getPort() + "/",
            new Timing(Duration.ofMillis(500), Duration.ofMillis(50), Duration.ofMillis(50), Duration.ofSeconds(60), Duration.ofMillis(100)));
        assertThat(probe.check()).isEqualTo(Result.UNCONFIRMED);
        eventually(probe, Result.UNREACHABLE);
        stallBody = false;
        eventually(probe, Result.REACHABLE);
    }

    @Test
    void aWrongAddressIsAnOutage() {
        assertThat(new IdentityProviderProbe("not a url", new Timing(Duration.ofSeconds(1), Duration.ofSeconds(5), Duration.ofMillis(10),
            Duration.ofSeconds(1), Duration.ofSeconds(1))).check()).isEqualTo(Result.UNREACHABLE);
    }
}
