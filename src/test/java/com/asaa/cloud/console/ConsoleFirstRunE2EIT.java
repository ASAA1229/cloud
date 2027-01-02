package com.asaa.cloud.console;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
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
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.options.AriaRole;

/**
 * A brand-new person signs in through a provider that, like the hosted preview's Auth0, keeps name and email out of
 * the access token: no page may be a dead end, and people must be shown by name.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConsoleFirstRunE2EIT {

    static final FakeOidcProvider IDP = FakeOidcProvider.start().profileOnlyInIdToken();
    static Playwright playwright;
    static Browser browser;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
        registry.add("asaa.cloud.oidc.issuer-uri", IDP::issuer);
        registry.add("asaa.cloud.oidc.jwk-set-uri", IDP::jwkSetUri);
    }

    @BeforeAll
    static void launch() {
        playwright = Playwright.create();
        browser = playwright.chromium().launch();
    }

    @AfterAll
    static void close() {
        if (playwright != null) {
            playwright.close();
        }
        IDP.close();
    }

    private static FakeOidcProvider.User user(String name) {
        String id = name.toLowerCase() + "-" + UUID.randomUUID().toString().substring(0, 8);
        return new FakeOidcProvider.User(id, id + "@example.test", name);
    }

    private Page signIn(BrowserContext context, FakeOidcProvider.User user) {
        Page page = context.newPage();
        IDP.nextSignIn(user);
        page.navigate("http://localhost:" + port + "/");
        click(page, "Sign in");
        assertThat(page.locator("#signed-in-user")).hasText(user.email());
        return page;
    }

    private static void click(Page page, String button) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(button).setExact(true)).click();
    }

    private static void open(Page page, String hash) {
        page.evaluate("h => { location.hash = h; }", hash);
    }

    private static void createOrganization(Page page) {
        page.fill("#org-slug", "first-" + UUID.randomUUID().toString().substring(0, 8));
        page.fill("#org-name", "First Org");
        click(page, "Create organization");
        assertThat(page.locator("#org-list")).containsText("First Org");
    }

    @Test
    void newPersonWithoutOrganizationIsToldWhatToDoOnEveryPage() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context, user("Nina"));
            for (String hash : List.of("#/iam", "#/iam/users", "#/iam/audit", "#/compute", "#/storage", "#/network")) {
                open(page, hash);
                assertThat(page.locator("#org-needed")).isVisible();
                assertThat(page.locator("#org-needed-id")).hasText((String) page.evaluate("() => workspace.me.id"));
                assertThat(page.locator("#storage-section")).isHidden();
            }
            open(page, "#/iam/roles");
            assertThat(page.locator("#role-list")).containsText("Owner");
            assertThat(page.locator("#org-needed")).isHidden();

            open(page, "#/compute");
            page.locator("#org-needed").getByRole(AriaRole.LINK).click();
            page.fill("#org-slug", "Bad Slug");
            click(page, "Create organization");
            assertThat(page.locator("#org-form-error")).containsText("slug: 3-40 characters");
            createOrganization(page);
            open(page, "#/compute");
            assertThat(page.locator("#org-needed")).isHidden();
            assertThat(page.locator("#project-form")).isVisible();

            // A reload silently signs in again and stays on the page.
            page.reload();
            assertThat(page.locator("#page-title")).hasText("Compute");
            assertThat(page.locator("#project-form")).isVisible();
            assertThat(page.url()).endsWith("/#/compute");

            // A lost connection is reported instead of leaving the button silently dead.
            context.setOffline(true);
            page.fill("#project-slug", "web");
            page.fill("#project-name", "Web");
            click(page, "Create project");
            assertThat(page.locator("#auth-error")).containsText("could not be reached");
        }
    }

    @Test
    void membersAreShownByNameAndCanBeRemoved() {
        try (BrowserContext owners = browser.newContext(); BrowserContext mates = browser.newContext()) {
            FakeOidcProvider.User mate = user("Mate");
            String mateId = (String) signIn(mates, mate).evaluate("() => workspace.me.id");
            Page page = signIn(owners, user("Olga"));
            createOrganization(page);
            open(page, "#/iam/users");
            assertThat(page.locator("#member-list")).containsText("Olga (you)");
            click(page, "Add by user id");
            page.fill("#member-user", mateId);
            click(page, "Add member");
            assertThat(page.locator("#member-list")).containsText(mate.email());

            click(page, "Remove " + mate.email());
            ConsoleDialogs.accept(page);
            assertThat(page.locator("#member-list")).not().containsText(mate.email());
            assertThat(page.locator("#member-form-error")).isEmpty();
        }
    }

    @Test
    void invitedPersonAcceptsAndTimesNameTheZone() {
        Browser.NewContextOptions kolkata = new Browser.NewContextOptions().setTimezoneId("Asia/Kolkata").setLocale("en-US");
        try (BrowserContext owners = browser.newContext(kolkata); BrowserContext mates = browser.newContext()) {
            FakeOidcProvider.User mate = user("Mate");
            Page page = signIn(owners, user("Olga"));
            createOrganization(page);
            open(page, "#/iam/users");
            for (String role : List.of("ADMIN", "VIEWER")) {
                click(page, "Invite someone");
                page.fill("#invite-email", mate.email());
                page.selectOption("#invite-role", role);
                click(page, "Invite");
                assertThat(page.locator("#invite-done")).containsText("No email is sent");
                assertThat(page.locator("#invitation-list li").first()).containsText("Pending");
                if ("ADMIN".equals(role)) {
                    click(page, "Withdraw the invitation for " + mate.email());
                    ConsoleDialogs.accept(page);
                    assertThat(page.locator("#invitation-list")).containsText("Withdrawn");
                }
            }
            Locator time = page.locator("#invitation-list time").first();
            assertThat(time).containsText("GMT+5:30");
            assertThat(time).hasAttribute("title", java.util.regex.Pattern.compile("\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d UTC"));

            // The person had no account when invited; the invitation waits for their first sign-in.
            Page matePage = signIn(mates, mate);
            assertThat(matePage.locator("#my-invitation-list")).containsText("First Org");
            assertThat(matePage.locator("#my-invitation-list li")).hasCount(1);
            click(matePage, "Accept the invitation to First Org");
            assertThat(matePage.locator("#org-list")).containsText("Viewer");
            assertThat(matePage.locator("#my-invitations")).isHidden();
            open(page, "#/iam");
            open(page, "#/iam/users");
            assertThat(page.locator("#member-list")).containsText(mate.email());
            assertThat(page.locator("#invitation-list")).containsText("Accepted");
        }
    }

    @Test
    void organizationAndProjectAreRenamedInTheConsole() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context, user("Rena"));
            createOrganization(page);
            for (String slug : List.of("web", "ops")) {
                if ("ops".equals(slug)) {
                    // The form is open for the first project and behind its button afterwards.
                    assertThat(page.locator("#project-form")).isHidden();
                    click(page, "New project");
                }
                page.fill("#project-slug", slug);
                page.fill("#project-name", slug);
                click(page, "Create project");
                assertThat(page.locator("#ws-project")).containsText(slug + " · " + slug);
            }
            click(page, "Rename project");
            page.fill("#rename-slug", "web");
            click(page, "Save");
            assertThat(page.locator("#rename-error")).containsText("already exists");
            page.fill("#rename-slug", "operations");
            page.fill("#rename-name", "Operations");
            click(page, "Save");
            assertThat(page.locator("#rename-dialog")).isHidden();
            assertThat(page.locator("#ws-project option:checked")).hasText("Operations · operations");

            open(page, "#/settings");
            click(page, "Rename organization First Org");
            page.fill("#rename-name", "Better Org");
            click(page, "Save");
            assertThat(page.locator("#org-list")).containsText("Better Org");
            assertThat(page.locator("#ws-org")).containsText("Better Org");
        }
    }

    @Test
    void instanceDeletedFromItsPageDisappearsFromTheListAndNetworksAreSuggested() {
        LocatorAssertions.ContainsTextOptions slow = new LocatorAssertions.ContainsTextOptions().setTimeout(30_000);
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context, user("Vera"));
            createOrganization(page);
            page.fill("#project-slug", "web");
            page.fill("#project-name", "Web");
            click(page, "Create project");
            assertThat(page.locator("#ws-project")).containsText("web");

            open(page, "#/network");
            page.fill("#resource-name", "net-1");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", slow);
            click(page, "New resource");
            page.selectOption("#resource-type", "network.subnet");
            assertThat(page.locator("#spec-network")).hasAttribute("list", "network-names");
            assertThat(page.locator("#network-names option")).hasAttribute("value", "net-1");

            open(page, "#/compute");
            page.fill("#resource-name", "web-1");
            page.selectOption("#spec-image", "debian-13");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", slow);
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Details of web-1")).click();
            page.locator("#instance-actions").getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Delete web-1")).click();
            ConsoleDialogs.accept(page);
            assertThat(page.locator("#resource-list")).containsText("No resources", slow);
        }
    }

    @Test
    void forgedIdTokenCannotChangeTheProfile() {
        try (BrowserContext context = browser.newContext()) {
            FakeOidcProvider.User owner = user("Olga");
            Page page = signIn(context, owner);
            Object result = page.evaluate("""
                async () => {
                  const send = idToken => apiFetch('/api/v1/me/profile', { method: 'PUT',
                    headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ idToken }) });
                  const [head, , sign] = auth.idToken.split('.');
                  const claims = { ...decodeJwtPayload(auth.idToken), email: 'boss@example.test' };
                  const forged = head + '.' + base64Url(new TextEncoder().encode(JSON.stringify(claims))) + '.' + sign;
                  // The access token has the right issuer and subject but another audience.
                  return [(await send(forged)).status, (await send(auth.accessToken)).status];
                }""");
            assertThat(result).isEqualTo(List.of(400, 400));
            assertThat(page.evaluate("async () => (await (await apiFetch('/api/v1/me')).json()).email")).isEqualTo(owner.email());
        }
    }
}
