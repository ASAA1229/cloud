package com.asaa.cloud.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.asaa.cloud.PostgresSupport;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import com.microsoft.playwright.options.AriaRole;

/**
 * Console UI for service accounts and API keys (IAM-10) in a real browser (headless Chromium) against the real API
 * and database. Sign-in goes through {@link FakeOidcProvider} (authorization code + PKCE, signed tokens), so this test
 * also runs without Docker; the Keycloak sign-in itself is covered by {@link ConsoleSignInE2EIT}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ServiceAccountConsoleE2EIT {

    static final FakeOidcProvider IDP = FakeOidcProvider.start();
    static final HttpClient HTTP = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
        registry.add("asaa.cloud.oidc.issuer-uri", IDP::issuer);
        registry.add("asaa.cloud.oidc.jwk-set-uri", IDP::jwkSetUri);
    }

    @LocalServerPort
    int port;

    static Playwright playwright;
    static Browser browser;

    String console;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch();
    }

    @AfterAll
    static void closeAll() {
        if (playwright != null) {
            playwright.close();
        }
        IDP.close();
    }

    @BeforeEach
    void setUp() {
        console = "http://localhost:" + port;
    }

    @Test
    void adminCreatesAccountUsesKeyRevokesAndDisables() throws Exception {
        try (BrowserContext context = browser.newContext()) {
            Page page = context.newPage();
            List<String> cspViolations = watchCsp(page);
            FakeOidcProvider.User owner = user("owner");
            signIn(page, owner);
            String orgId = createOrganization(page);

            Locator section = page.locator("#sa-section");
            PlaywrightAssertions.assertThat(section).isVisible();
            PlaywrightAssertions.assertThat(page.locator("#sa-org-name")).hasText("SA Org");
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("No service accounts yet");

            // Invalid name: the API's validation message is shown, nothing is created.
            page.fill("#sa-name", "Bad Name");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create service account")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-form-error")).not().isEmpty();
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("No service accounts yet");

            page.fill("#sa-name", "deploy-bot");
            page.selectOption("#sa-role", "MEMBER");
            page.fill("#sa-description", "Deploys from CI");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create service account")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("deploy-bot");
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("MEMBER");
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("Deploys from CI");
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("ACTIVE");
            PlaywrightAssertions.assertThat(page.locator("#sa-form-error")).isEmpty();
            // The new account is selected, so its keys are shown right away.
            PlaywrightAssertions.assertThat(page.locator("#sa-keys-title")).hasText("API keys of deploy-bot");
            PlaywrightAssertions.assertThat(page.locator("#sa-key-list")).containsText("No API keys yet");

            String secret = createKey(page, "ci", "30");
            assertThat(secret).startsWith("asaa_sk_");
            PlaywrightAssertions.assertThat(page.locator("#sa-key-list")).containsText("ci");
            PlaywrightAssertions.assertThat(page.locator("#sa-key-list")).containsText("never used");
            String storage = (String) page.evaluate("() => JSON.stringify({ s: { ...sessionStorage }, l: { ...localStorage } })");
            assertThat(storage).as("the secret is never written to browser storage").doesNotContain(secret);

            // The key works against the API with the account's MEMBER role.
            assertThat(get("/api/v1/organizations/" + orgId + "/projects", secret)).isEqualTo(200);

            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("I have stored it")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-secret")).isHidden();
            assertThat(page.locator("#sa-secret-value").textContent()).as("secret removed from the page").isEmpty();

            // At most two active keys: the third is refused with the API's reason.
            createKey(page, "laptop", "90");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("I have stored it")).click();
            page.fill("#sa-key-name", "third");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create key")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-key-form-error")).containsText("At most 2 active keys");
            PlaywrightAssertions.assertThat(page.locator("#sa-secret")).isHidden();

            // Out-of-range expiry is caught before the request.
            page.fill("#sa-key-name", "too-long");
            page.fill("#sa-key-days", "400");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create key")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-key-form-error")).containsText("1 to 365");

            page.onceDialog(dialog -> dialog.accept());
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Revoke key ci")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-key-list")).containsText("REVOKED");
            PlaywrightAssertions.assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Revoke key ci")))
                .hasCount(0);
            assertThat(get("/api/v1/organizations/" + orgId + "/projects", secret)).as("revoked key").isEqualTo(401);

            // Cancelling the confirmation changes nothing.
            page.onceDialog(dialog -> dialog.dismiss());
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Disable deploy-bot")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("ACTIVE");

            page.onceDialog(dialog -> dialog.accept());
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Disable deploy-bot")).click();
            PlaywrightAssertions.assertThat(page.locator("#sa-list")).containsText("DISABLED");
            PlaywrightAssertions.assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Disable deploy-bot")))
                .hasCount(0);
            PlaywrightAssertions.assertThat(page.locator("#sa-key-form")).isHidden();
            PlaywrightAssertions.assertThat(page.locator("#sa-key-list")).not().containsText("ACTIVE");

            // Signing out removes the section.
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign out")).click();
            page.waitForURL(console + "/");
            PlaywrightAssertions.assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in"))).isVisible();
            PlaywrightAssertions.assertThat(section).isHidden();

            assertThat(cspViolations).as("Content Security Policy violations").isEmpty();
        }
    }

    @Test
    void membersDoNotSeeServiceAccounts() {
        try (BrowserContext ownerContext = browser.newContext(); BrowserContext memberContext = browser.newContext()) {
            Page ownerPage = ownerContext.newPage();
            signIn(ownerPage, user("owner"));
            String orgId = createOrganization(ownerPage);

            Page memberPage = memberContext.newPage();
            FakeOidcProvider.User member = user("member");
            signIn(memberPage, member);
            String memberId = (String) memberPage.evaluate("() => workspace.me.id");

            // The owner adds the second person as MEMBER, using the owner's in-memory session.
            Object status = ownerPage.evaluate("""
                async ([org, userId]) => (await apiFetch('/api/v1/organizations/' + org + '/members/' + userId, {
                  method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ role: 'MEMBER' })
                })).status""", List.of(orgId, memberId));
            assertThat(status).isEqualTo(200);

            memberPage.evaluate("() => loadSignedInView()");
            PlaywrightAssertions.assertThat(memberPage.locator("#workspace-section")).isVisible();
            PlaywrightAssertions.assertThat(memberPage.locator("#org-list")).containsText("MEMBER");
            PlaywrightAssertions.assertThat(memberPage.locator("#sa-section")).isHidden();
            PlaywrightAssertions.assertThat(ownerPage.locator("#sa-section")).isVisible();
        }
    }

    private static FakeOidcProvider.User user(String prefix) {
        String id = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        return new FakeOidcProvider.User(id, id + "@example.test", "SA " + prefix);
    }

    private void signIn(Page page, FakeOidcProvider.User user) {
        IDP.nextSignIn(user);
        page.navigate(console + "/");
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click();
        page.waitForURL(console + "/");
        PlaywrightAssertions.assertThat(page.locator("#signed-in-user")).hasText(user.email());
    }

    /** Creates an organization through the form and returns its id (the workspace picker's value). */
    private String createOrganization(Page page) {
        String slug = "sa-" + UUID.randomUUID().toString().substring(0, 8);
        page.fill("input[name=slug]", slug);
        page.fill("input[name=name]", "SA Org");
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create organization")).click();
        PlaywrightAssertions.assertThat(page.locator("#org-list")).containsText(slug);
        PlaywrightAssertions.assertThat(page.locator("#ws-org option:checked")).containsText("SA Org");
        return page.locator("#ws-org").inputValue();
    }

    /** Creates a key through the form and returns the secret shown once. */
    private static String createKey(Page page, String name, String days) {
        page.fill("#sa-key-name", name);
        page.fill("#sa-key-days", days);
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create key")).click();
        PlaywrightAssertions.assertThat(page.locator("#sa-secret")).isVisible();
        PlaywrightAssertions.assertThat(page.locator("#sa-key-form-error")).isEmpty();
        return page.locator("#sa-secret-value").textContent();
    }

    private int get(String path, String apiKey) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(console + path))
            .header("Authorization", "Bearer " + apiKey).header("Accept", "application/json").GET().build();
        return HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static List<String> watchCsp(Page page) {
        List<String> violations = new ArrayList<>();
        page.onConsoleMessage(message -> {
            if (message.text().contains("Content Security Policy")) {
                violations.add(message.text());
            }
        });
        return violations;
    }
}
