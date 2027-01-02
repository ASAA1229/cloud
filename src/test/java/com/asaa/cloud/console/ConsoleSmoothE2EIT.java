package com.asaa.cloud.console;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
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
import com.microsoft.playwright.options.ReducedMotion;

/**
 * How the console behaves while it works: lists change in place, a refresh keeps what is shown, remembered answers end
 * with a change, another organization or the session, and the keyboard focus and "less motion" are respected.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConsoleSmoothE2EIT {

    static final FakeOidcProvider IDP = FakeOidcProvider.start().profileOnlyInIdToken();
    static final LocatorAssertions.ContainsTextOptions SLOW = new LocatorAssertions.ContainsTextOptions().setTimeout(30_000);
    static Playwright playwright;
    static Browser browser;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
        registry.add("asaa.cloud.oidc.issuer-uri", IDP::issuer);
        registry.add("asaa.cloud.oidc.jwk-set-uri", IDP::jwkSetUri);
        registry.add("asaa.cloud.rate-limit.enabled", () -> "false");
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

    @Test
    void aNewResourceAppearsAndFinishesWithoutRedrawingTheOthers() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context);
            open(page, "#/network");
            page.fill("#resource-name", "net-1");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", SLOW);
            assertThat(page.locator("#resource-form")).isHidden();
            assertThat(page.locator("#resource-new")).isFocused();

            page.evaluate("() => { window.firstRow = document.querySelector('#resource-list li'); }");
            click(page, "New resource");
            assertThat(page.locator("#resource-type")).isFocused();
            page.fill("#resource-name", "net-2");
            List<String> asked = Collections.synchronizedList(new ArrayList<>());
            page.onRequest(request -> asked.add(request.url()));
            click(page, "Create resource");
            Locator second = page.locator("#resource-list li", new Page.LocatorOptions().setHasText("net-2"));
            assertThat(second).isVisible();
            assertThat(second).containsText("Active", SLOW);
            assertThat(page.evaluate("() => firstRow.isConnected && firstRow === document.querySelector('#resource-list li')")).isEqualTo(true);
            page.waitForTimeout(1500);
            // Once after the change and once when it finished; the looks in between ask for the resources only.
            assertThat(asked.stream().filter(url -> url.endsWith("/quotas")).count()).isLessThanOrEqualTo(2);

            Locator remove = page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete net-2"));
            remove.press("Enter");
            assertThat(page.locator("#confirm-dialog")).isVisible();
            assertThat(page.locator("#confirm-cancel")).isFocused();
            page.keyboard().press("Escape");
            assertThat(page.locator("#confirm-dialog")).isHidden();
            assertThat(remove).isFocused();
            assertThat(second).containsText("Active");
            remove.press("Enter");
            ConsoleDialogs.accept(page);
            assertThat(second).hasCount(0, new LocatorAssertions.HasCountOptions().setTimeout(30_000));
            assertThat(page.evaluate("() => firstRow.isConnected && document.activeElement !== document.body")).isEqualTo(true);
        }
    }

    @Test
    void aRefreshKeepsWhatIsShownAndAReloadReturnsToTheChosenProject() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context);
            page.evaluate("async () => { await apiFetch(projectsPath(), { method: 'POST', headers: { 'Content-Type': 'application/json' },"
                + " body: JSON.stringify({ slug: 'ops', name: 'Operations' }) }); await loadSignedInView(); }");
            page.selectOption("#ws-project", new com.microsoft.playwright.options.SelectOption().setLabel("Operations · ops"));
            open(page, "#/network");
            page.fill("#resource-name", "ops-net");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", SLOW);
            open(page, "#/monitoring");
            assertThat(page.locator("#http-stats")).containsText("API requests");

            page.evaluate("() => { const real = fetch; window.fetch = async (...a) => { await new Promise(r => setTimeout(r, 900)); return real(...a); }; }");
            open(page, "#/network");
            assertThat((Boolean) page.evaluate("() => document.querySelector('#resource-list').innerText.includes('ops-net')"))
                .as("the last content is there at once").isTrue();
            assertThat(page.locator("#progress")).isVisible();
            assertThat(page.locator("#progress")).isHidden();

            page.reload();
            assertThat(page.locator("#ws-project option:checked")).hasText("Operations · ops");
            assertThat(page.locator("#resource-list")).containsText("ops-net");
        }
    }

    /** The answer to a create arrives after the person went to another project, and before that project's own list. */
    @Test
    void anAnswerForThePreviousProjectIsNotPutIntoTheNewList() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context);
            page.evaluate("async () => { await apiFetch(projectsPath(), { method: 'POST', headers: { 'Content-Type': 'application/json' },"
                + " body: JSON.stringify({ slug: 'ops', name: 'Operations' }) }); await loadSignedInView(); }");
            page.selectOption("#ws-project", new com.microsoft.playwright.options.SelectOption().setLabel("Operations · ops"));
            open(page, "#/network");
            page.fill("#resource-name", "ops-net");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", SLOW);
            page.selectOption("#ws-project", new com.microsoft.playwright.options.SelectOption().setLabel("Web · web"));
            assertThat(page.locator("#resource-list")).containsText("No resources");

            page.fill("#resource-name", "late-net");
            page.evaluate("() => { const real = fetch; window.fetch = async (url, options) => { const answer = await real(url, options);"
                + " const wait = options && options.method === 'POST' ? 700 : String(url).endsWith('/resources') ? 1500 : 0;"
                + " await new Promise(r => setTimeout(r, wait)); return answer; };"
                + " window.mixed = false; new MutationObserver(() => { if (document.querySelector('#ws-project option:checked').textContent.includes('ops')"
                + " && document.getElementById('resource-list').textContent.includes('late-net')) window.mixed = true; })"
                + " .observe(document.getElementById('resource-list'), { childList: true, subtree: true, characterData: true }); }");
            click(page, "Create resource");
            page.selectOption("#ws-project", new com.microsoft.playwright.options.SelectOption().setLabel("Operations · ops"));
            assertThat(page.locator("#resource-list")).containsText("ops-net");
            page.waitForTimeout(2000);
            assertThat(page.locator("#resource-list")).containsText("ops-net");
            assertThat(page.evaluate("() => mixed || workspace.resources.some(r => r.name === 'late-net')")).isEqualTo(false);
            page.selectOption("#ws-project", new com.microsoft.playwright.options.SelectOption().setLabel("Web · web"));
            assertThat(page.locator("#resource-list")).containsText("late-net");
        }
    }

    /** The session at the identity provider is over, so the next person in this tab may be somebody else. */
    @Test
    void anExpiredSessionForgetsTheChosenOrganization() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context);
            assertThat(page.evaluate("() => sessionStorage.getItem(PLACE_KEY) !== null")).isEqualTo(true);
            open(page, "#/network");
            context.clearCookies();
            page.reload();
            assertThat(page.locator("#signin-needed")).isVisible();
            assertThat(page.evaluate("() => sessionStorage.length")).isEqualTo(0);
        }
    }

    @Test
    void nothingOfAnOrganizationOrASessionIsKept() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context);
            String first = (String) page.evaluate("() => workspace.orgId");
            open(page, "#/network");
            page.fill("#resource-name", "first-net");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", SLOW);
            // A change drops every remembered answer at once.
            assertThat(page.evaluate("async () => { const before = answers.size; await apiFetch(orgPath() + '/policy', { method: 'PUT',"
                + " headers: { 'Content-Type': 'application/json' }, body: '{}' }); return before > 0 && answers.size === 0; }")).isEqualTo(true);

            open(page, "#/settings");
            click(page, "New organization");
            page.fill("#org-name", "Second Org");
            page.fill("#org-slug", "second-" + suffix());
            click(page, "Create organization");
            assertThat(page.locator("#project-form")).isVisible();
            assertThat(page.evaluate("id => [...answers.keys()].some(path => path.includes(id))", first)).isEqualTo(false);
            assertThat(page.locator("main")).not().containsText("first-net");
            page.selectOption("#ws-org", first);
            open(page, "#/network");
            assertThat(page.locator("#resource-list")).containsText("first-net");

            // The session ends while the page stays open.
            page.evaluate("() => signedOutLocally('Your session ended. Please sign in again.')");
            assertThat(page.locator("#signin-needed")).isVisible();
            assertThat(page.locator("main")).not().containsText("first-net");
            assertThat(page.locator("main")).not().containsText("Second Org");
            assertThat(page.evaluate("() => answers.size + sessionStorage.length + localStorage.length")).isEqualTo(0);
        }
    }

    @Test
    void theAccountMenuWorksFromTheKeyboardAndLessMotionIsRespected() {
        try (BrowserContext context = browser.newContext(new Browser.NewContextOptions().setReducedMotion(ReducedMotion.REDUCE))) {
            Page page = signIn(context);
            Locator toggle = page.locator("#account-toggle");
            assertThat(toggle).hasAttribute("aria-expanded", "false");
            toggle.press("Enter");
            assertThat(page.locator("#signed-in-user")).isVisible();
            assertThat(toggle).hasAttribute("aria-expanded", "true");
            page.keyboard().press("Escape");
            assertThat(page.locator("#account-menu")).isHidden();
            assertThat(toggle).isFocused();
            open(page, "#/monitoring");
            assertThat(page.evaluate("() => document.getAnimations().length")).isEqualTo(0);
            assertThat(page.evaluate("() => getComputedStyle(document.getElementById('monitoring-section')).animationName")).isEqualTo("none");
        }
        try (BrowserContext context = browser.newContext(new Browser.NewContextOptions().setReducedMotion(ReducedMotion.NO_PREFERENCE))) {
            Page page = signIn(context);
            open(page, "#/monitoring");
            assertThat(page.evaluate("() => getComputedStyle(document.getElementById('monitoring-section')).animationName")).isEqualTo("enter");
        }
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /** A new person with an organization and the project "Web". */
    private Page signIn(BrowserContext context) {
        String id = "smooth-" + suffix();
        Page page = context.newPage();
        IDP.nextSignIn(new FakeOidcProvider.User(id, id + "@example.test", "Sam"));
        page.navigate("http://localhost:" + port + "/");
        click(page, "Sign in");
        assertThat(page.locator("#org-form")).isVisible();
        page.fill("#org-name", "Smooth Org");
        page.fill("#org-slug", id);
        click(page, "Create organization");
        page.fill("#project-name", "Web");
        page.fill("#project-slug", "web");
        click(page, "Create project");
        assertThat(page.locator("#ws-project option:checked")).hasText("Web · web");
        return page;
    }

    private static void click(Page page, String button) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(button).setExact(true)).click();
    }

    private static void open(Page page, String hash) {
        page.evaluate("h => new Promise(done => { addEventListener('hashchange', () => done(), { once: true }); location.hash = h; })", hash);
    }
}
