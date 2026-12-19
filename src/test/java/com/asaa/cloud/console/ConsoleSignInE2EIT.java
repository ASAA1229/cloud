package com.asaa.cloud.console;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.asaa.cloud.KeycloakTestServer;
import com.asaa.cloud.PostgresSupport;
import com.jayway.jsonpath.JsonPath;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import com.microsoft.playwright.options.AriaRole;

/**
 * Real browser (headless Chromium) signs in to the console through the real Keycloak login page with
 * authorization code + PKCE, uses the API, survives a reload (silent sign-in) and signs out.
 * The browser also enforces the console's Content Security Policy. Needs Docker; skipped in no-Docker mode.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisabledIfEnvironmentVariable(named = "ASAA_TEST_DATABASE_URL", matches = ".+",
    disabledReason = "Needs Docker for Keycloak; no-Docker mode is active")
class ConsoleSignInE2EIT {

    static final String PASSWORD = "Correct-Horse-Battery-9";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
        registry.add("asaa.cloud.oidc.issuer-uri", KeycloakTestServer::issuer);
    }

    @LocalServerPort
    int port;

    static Playwright playwright;
    static Browser browser;

    String console;
    String email;

    @BeforeAll
    static void launchBrowser() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch();
    }

    @AfterAll
    static void closeBrowser() {
        if (playwright != null) {
            playwright.close();
        }
    }

    @BeforeEach
    void prepareRealm() throws Exception {
        console = "http://localhost:" + port;

        // The shipped realm allows http://localhost:8080; point the console client at this test's random port.
        String clientId = JsonPath.read(KeycloakTestServer.adminGet("/clients?clientId=asaa-cloud-console"), "$[0].id");
        String client = JsonPath.parse(KeycloakTestServer.adminGet("/clients/" + clientId))
            .set("$.redirectUris", List.of(console + "/*"))
            .set("$.webOrigins", List.of(console))
            .put("$.attributes", "post.logout.redirect.uris", console + "/*")
            .jsonString();
        assertThat(KeycloakTestServer.admin("PUT", "/clients/" + clientId, client).statusCode()).isEqualTo(204);

        // A test user whose mandatory TOTP enrolment is cleared, so the browser can sign in with a password alone.
        email = "e2e-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String user = """
            {"username":"%s","email":"%s","emailVerified":true,"enabled":true,"firstName":"E2E","lastName":"User",
             "credentials":[{"type":"password","value":"%s","temporary":false}]}""".formatted(email, email, PASSWORD);
        var created = KeycloakTestServer.admin("POST", "/users", user);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String userId = JsonPath.read(KeycloakTestServer.adminGet("/users?exact=true&username=" + email), "$[0].id");
        assertThat(KeycloakTestServer.admin("PUT", "/users/" + userId, "{\"requiredActions\":[]}").statusCode()).isEqualTo(204);
    }

    @Test
    void signInUseApiReloadAndSignOut() {
        try (BrowserContext context = browser.newContext()) {
            Page page = context.newPage();
            List<String> cspViolations = new ArrayList<>();
            page.onConsoleMessage(message -> {
                if (message.text().contains("Content Security Policy")) {
                    cspViolations.add(message.text());
                }
            });

            page.navigate(console + "/");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in")).click();

            page.waitForURL(url -> url.startsWith(KeycloakTestServer.issuer()));
            page.fill("#username", email);
            page.fill("#password", PASSWORD);
            page.click("#kc-login");

            page.waitForURL(console + "/");
            PlaywrightAssertions.assertThat(page.locator("#signed-in-user")).hasText(email);
            assertThat(page.url()).as("code and state removed from the address bar").isEqualTo(console + "/");
            String storage = (String) page.evaluate("() => JSON.stringify({ s: { ...sessionStorage }, l: { ...localStorage } })");
            assertThat(storage).as("no tokens in browser storage").doesNotContain("eyJ");

            String slug = "e2e-" + UUID.randomUUID().toString().substring(0, 8);
            page.fill("input[name=slug]", slug);
            page.fill("input[name=name]", "E2E Org");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create organization")).click();
            PlaywrightAssertions.assertThat(page.locator("#org-list")).containsText(slug);
            PlaywrightAssertions.assertThat(page.locator("#org-list")).containsText("E2E Org");
            PlaywrightAssertions.assertThat(page.locator("#org-list")).containsText("OWNER");

            // Projects & resources: create a project, a simulated VM, then delete it.
            String projectSlug = "prj-" + UUID.randomUUID().toString().substring(0, 8);
            page.fill("input[name=projectSlug]", projectSlug);
            page.fill("input[name=projectName]", "E2E Project");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create project")).click();
            PlaywrightAssertions.assertThat(page.locator("#ws-project option:checked")).containsText(projectSlug);
            PlaywrightAssertions.assertThat(page.locator("#resource-list")).containsText("No resources");

            page.selectOption("#resource-type", "compute.vm");
            page.fill("input[name=resourceName]", "web-1");
            page.selectOption("#spec-image", "debian-13");
            page.fill("#spec-vcpus", "2");
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Create resource")).click();
            PlaywrightAssertions.assertThat(page.locator("#resource-list")).containsText("web-1");
            PlaywrightAssertions.assertThat(page.locator("#resource-list")).containsText("ACTIVE");
            PlaywrightAssertions.assertThat(page.locator("#resource-list")).containsText("Simulated");
            PlaywrightAssertions.assertThat(page.locator("#resource-list")).containsText("vcpus 2");
            PlaywrightAssertions.assertThat(page.locator("#simulated-note")).isVisible();
            PlaywrightAssertions.assertThat(page.locator("#quota-line")).containsText("VMs 1/5");
            PlaywrightAssertions.assertThat(page.locator("#quota-line")).containsText("vCPUs 2/16");

            page.onceDialog(dialog -> dialog.accept());
            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete web-1")).click();
            PlaywrightAssertions.assertThat(page.locator("#resource-list")).containsText("No resources");

            // Reload: tokens were only in memory; the console silently resumes the Keycloak session.
            page.reload();
            page.waitForURL(console + "/");
            PlaywrightAssertions.assertThat(page.locator("#signed-in-user")).hasText(email);
            PlaywrightAssertions.assertThat(page.locator("#org-list")).containsText(slug);

            page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign out")).click();
            page.waitForURL(console + "/");
            PlaywrightAssertions.assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in"))).isVisible();
            page.reload();
            PlaywrightAssertions.assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Sign in"))).isVisible();
            PlaywrightAssertions.assertThat(page.locator("#signed-in-user")).hasCount(0);

            assertThat(cspViolations).as("Content Security Policy violations").isEmpty();
        }
    }
}
