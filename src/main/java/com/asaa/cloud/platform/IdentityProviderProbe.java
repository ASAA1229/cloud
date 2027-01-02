package com.asaa.cloud.platform;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Asks whether the identity provider answers. The question runs in the background with a generous time limit, because
 * right after a start the first TLS connection of a small instance can take many seconds although the provider is fast;
 * a page never waits longer than {@link Timing#pageWait}. One failed question is repeated soon, and only the second failure
 * in a row counts as an outage, which is then checked again every few seconds.
 */
class IdentityProviderProbe {

    /** UNCONFIRMED: no answer yet, or one failure that is being checked again. */
    enum Result { REACHABLE, UNREACHABLE, UNCONFIRMED }

    record Timing(Duration request, Duration pageWait, Duration recheck, Duration reachableFor, Duration unreachableFor) {
        static final Timing DEFAULT = new Timing(Duration.ofSeconds(10), Duration.ofSeconds(2), Duration.ofSeconds(5),
            Duration.ofSeconds(60), Duration.ofSeconds(5));
    }

    private final String target;
    private final Timing timing;
    private final HttpClient http;

    private Result known = Result.UNCONFIRMED;
    private Instant validUntil = Instant.EPOCH;
    private CompletableFuture<Void> running;

    IdentityProviderProbe(String target, Timing timing) {
        this.target = target;
        this.timing = timing;
        this.http = HttpClient.newBuilder().connectTimeout(timing.request()).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    Result check() {
        CompletableFuture<Void> question;
        synchronized (this) {
            if (Instant.now().isBefore(validUntil)) {
                return known;
            }
            if (running == null) {
                running = new CompletableFuture<>();
                Thread.ofVirtual().name("identity-provider-probe").start(this::ask);
            }
            question = running;
        }
        try {
            question.get(timing.pageWait().toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException | ExecutionException e) {
            // still asking: answer with what is known
        }
        synchronized (this) {
            // An old "reachable" is not proof for now; an outage stays reported until the provider answers again.
            return Instant.now().isBefore(validUntil) || known == Result.UNREACHABLE ? known : Result.UNCONFIRMED;
        }
    }

    private void ask() {
        boolean ok = false;
        try {
            ok = answers();
            if (!ok) {
                Thread.sleep(timing.recheck());
                ok = answers();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            CompletableFuture<Void> done;
            synchronized (this) {
                known = ok ? Result.REACHABLE : Result.UNREACHABLE;
                validUntil = Instant.now().plus(ok ? timing.reachableFor() : timing.unreachableFor());
                done = running;
                running = null;
            }
            done.complete(null);
        }
    }

    /** The limit covers the whole answer: the request's own timeout may stop counting once the headers are there. */
    private boolean answers() throws InterruptedException {
        CompletableFuture<HttpResponse<Void>> call;
        try {
            call = http.sendAsync(HttpRequest.newBuilder(URI.create(target)).timeout(timing.request()).GET().build(),
                HttpResponse.BodyHandlers.discarding());
        } catch (IllegalArgumentException e) {
            return false;
        }
        try {
            int status = call.get(timing.request().toMillis(), TimeUnit.MILLISECONDS).statusCode();
            return status >= 200 && status < 300;
        } catch (TimeoutException | ExecutionException e) {
            return false;
        } finally {
            call.cancel(true); // no effect on a finished call
        }
    }
}
