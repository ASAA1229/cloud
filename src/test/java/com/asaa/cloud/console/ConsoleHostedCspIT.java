package com.asaa.cloud.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import com.microsoft.playwright.options.AriaRole;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The console as Vercel serves it: the real files at the hosted address with exactly the headers of static/vercel.json, in
 * a real browser. The API, the web fonts and the identity provider are stand-ins at their real addresses, so nothing external
 * is contacted and neither Docker nor a database is needed. The signed-in pages are covered by the other browser tests: this
 * server sends the same policy (ContentSecurityPolicyTest). {@code ASAA_CSP_LIVE=true}, by hand, lets the real font host and
 * identity provider answer, up to the real sign-in page.
 */
class ConsoleHostedCspIT {

    static final String SITE = "https://cloud-dashboard-black.vercel.app";
    static final String IDENTITY = "https://dev-w6xjx46hg3jssm5m.us.auth0.com";
    static final Path FILES = Path.of("src/main/resources/static");
    static final Map<String, String> TYPES = Map.of("html", "text/html; charset=utf-8", "js", "text/javascript", "css", "text/css");
    static final Map<String, String> CORS = Map.of("Access-Control-Allow-Origin", "*");

    static Playwright playwright;
    static Browser browser;
    static Map<String, String> hostedHeaders;

    /** What the browser reported and asked for. */
    record Visit(Page page, List<String> violations, List<String> authorizations, List<String> tokenCalls) {
    }

    @BeforeAll
    static void launch() throws IOException {
        JsonNode rule = JsonMapper.builder().build().readTree(Files.readString(FILES.resolve("vercel.json"))).path("headers").path(0);
        assertThat(rule.path("source").asString()).isEqualTo("/(.*)");
        hostedHeaders = new HashMap<>();
        rule.path("headers").forEach(h -> hostedHeaders.put(h.path("key").asString(), h.path("value").asString()));
        playwright = Playwright.create();
        browser = playwright.chromium().launch();
    }

    @AfterAll
    static void close() {
        if (playwright != null) {
            playwright.close();
        }
    }

    @Test
    void fontsSignInTokenCallAndSilentSignInWorkUnderTheHostedPolicy() {
        try (BrowserContext context = browser.newContext()) {
            Visit visit = open(context, hostedHeaders.get("Content-Security-Policy"), false);
            Page page = visit.page();
            page.waitForRequest("https://fonts.gstatic.com/**", () -> page.navigate(SITE + "/"));
            page.waitForResponse(IDENTITY + "/oauth/token", () -> clickSignIn(page));
            assertThat(visit.authorizations().getFirst()).contains("redirect_uri=https%3A%2F%2Fcloud-dashboard-black.vercel.app%2F&");
            PlaywrightAssertions.assertThat(page.locator("#signed-in-user")).hasText("csp@example.test");

            page.waitForResponse(IDENTITY + "/oauth/token", page::reload);
            PlaywrightAssertions.assertThat(page.locator("#signed-in-user")).hasText("csp@example.test");
            assertThat(visit.authorizations().getLast()).contains("prompt=none");
            assertThat(visit.tokenCalls()).hasSize(2);
            assertThat(visit.violations()).isEmpty();
        }
    }

    @ParameterizedTest
    @CsvSource(quoteCharacter = '"', value = {
        "script-src, 'self', script-src-elem " + SITE,
        "style-src, https://fonts.googleapis.com, style-src-elem https://fonts.googleapis.com",
        "font-src, https://fonts.gstatic.com, font-src https://fonts.gstatic.com",
        "connect-src, 'self', connect-src " + SITE,
        "connect-src, " + IDENTITY + ", connect-src " + IDENTITY,
    })
    void aPolicyThatLacksSomethingTheConsoleNeedsIsNoticed(String directive, String source, String blocked) {
        String policy = hostedHeaders.get("Content-Security-Policy");
        Matcher sources = Pattern.compile(directive + " [^;]*").matcher(policy);
        assertThat(sources.find()).isTrue();
        String less = policy.replace(sources.group(), sources.group().replace(" " + source, ""));
        assertThat(less).isNotEqualTo(policy);
        try (BrowserContext context = browser.newContext()) {
            Visit visit = open(context, less, false);
            visit.page().navigate(SITE + "/");
            if (source.equals(IDENTITY)) {
                clickSignIn(visit.page());
            }
            visit.page().waitForCondition(() -> visit.violations().stream().anyMatch(v -> v.startsWith(blocked)));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ASAA_CSP_LIVE", matches = "true")
    void theRealIdentityProviderShowsItsSignInPage() {
        try (BrowserContext context = browser.newContext()) {
            Visit visit = open(context, hostedHeaders.get("Content-Security-Policy"), true);
            Page page = visit.page();
            page.navigate(SITE + "/");
            page.waitForFunction("() => [...document.fonts].some(font => font.status === 'loaded')");
            clickSignIn(page);
            page.waitForURL(url -> url.startsWith(IDENTITY + "/u/login"));
            page.waitForSelector("input[name=username], input[name=email]");
            assertThat(visit.violations()).isEmpty();
        }
    }

    private static void clickSignIn(Page page) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).first().click();
    }

    private static Visit open(BrowserContext context, String policy, boolean live) {
        Page page = context.newPage();
        Visit visit = new Visit(page, new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        page.exposeBinding("reportViolation", (source, args) -> visit.violations().add(String.valueOf(args[0])));
        page.addInitScript("document.addEventListener('securitypolicyviolation', "
            + "e => window.reportViolation(e.effectiveDirective + ' ' + e.blockedURI))");
        Map<String, String> headers = new HashMap<>(hostedHeaders);
        headers.put("Content-Security-Policy", policy);
        page.route(SITE + "/**", route -> site(route, headers));
        if (!live) {
            page.route("https://fonts.googleapis.com/**", route -> fulfill(route, 200, Map.of(), "text/css",
                "@font-face { font-family: 'DM Sans'; src: url(https://fonts.gstatic.com/s/stand-in.woff2) format('woff2'); }"));
            page.route("https://fonts.gstatic.com/**", route -> fulfill(route, 200, CORS, "font/woff2", ""));
            AtomicReference<String> nonce = new AtomicReference<>("");
            page.route(IDENTITY + "/**", route -> identityProvider(route, visit, nonce));
        }
        return visit;
    }

    private static void site(Route route, Map<String, String> headers) {
        String path = URI.create(route.request().url()).getPath();
        if (path.equals("/api/v1/platform/console-config")) {
            fulfill(route, 200, headers, "application/json", """
                {"authEnabled":true,"issuer":"%1$s","clientId":"%2$s","scope":"openid profile email","audience":"asaa-cloud-api",
                 "authorizationEndpoint":"%1$s/authorize","tokenEndpoint":"%1$s/oauth/token","endSessionEndpoint":"%1$s/oidc/logout"}"""
                .formatted(IDENTITY, System.getenv().getOrDefault("ASAA_CSP_LIVE_CLIENT_ID", "hosted-csp-test")));
            return;
        }
        if (path.equals("/api/v1/me")) { // somebody who belongs to no organization yet
            fulfill(route, 200, headers, "application/json",
                "{\"id\":\"00000000-0000-0000-0000-000000000001\",\"email\":\"csp@example.test\",\"displayName\":\"Policy Check\",\"organizations\":[]}");
            return;
        }
        if (path.startsWith("/api/")) {
            fulfill(route, 503, headers, "application/problem+json", "{\"title\":\"No API in this test\",\"status\":503}");
            return;
        }
        Path file = FILES.resolve(path.equals("/") ? "index.html" : path.substring(1));
        if (!Files.isRegularFile(file)) {
            fulfill(route, 404, headers, "text/plain", "");
            return;
        }
        try {
            String name = file.getFileName().toString();
            fulfill(route, 200, headers, TYPES.get(name.substring(name.lastIndexOf('.') + 1)), Files.readString(file));
        } catch (IOException e) {
            route.abort();
        }
    }

    private static void identityProvider(Route route, Visit visit, AtomicReference<String> nonce) {
        String url = route.request().url();
        if (url.equals(IDENTITY + "/oauth/token")) {
            visit.tokenCalls().add(route.request().postData());
            String idToken = "e30." + Base64.getUrlEncoder().withoutPadding().encodeToString(
                "{\"sub\":\"csp\",\"nonce\":\"%s\"}".formatted(nonce.get()).getBytes(StandardCharsets.UTF_8)) + ".x";
            fulfill(route, 200, CORS, "application/json",
                "{\"access_token\":\"stand-in\",\"token_type\":\"Bearer\",\"expires_in\":300,\"id_token\":\"" + idToken + "\"}");
            return;
        }
        visit.authorizations().add(url);
        nonce.set(parameter(url, "nonce"));
        fulfill(route, 200, Map.of(), "text/html", "<title>Identity provider</title><script>location.replace('"
            + SITE + "/?code=c1&state=" + parameter(url, "state") + "')</script>");
    }

    private static String parameter(String url, String name) {
        Matcher value = Pattern.compile("[?&]" + name + "=([^&]*)").matcher(url);
        assertThat(value.find()).as(name).isTrue();
        return value.group(1);
    }

    private static void fulfill(Route route, int status, Map<String, String> headers, String contentType, String body) {
        route.fulfill(new Route.FulfillOptions().setStatus(status).setHeaders(headers).setContentType(contentType).setBody(body));
    }
}
