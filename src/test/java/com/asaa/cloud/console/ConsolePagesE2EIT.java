package com.asaa.cloud.console;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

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
import com.microsoft.playwright.Route;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.FilePayload;

/**
 * The access policy form, approvals, usage, audit log, compute power and networking pages in a real browser,
 * for an owner, an admin, a viewer and a person without an organization, at desktop and phone width.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ConsolePagesE2EIT {

    static final FakeOidcProvider IDP = FakeOidcProvider.start().profileOnlyInIdToken();
    static final LocatorAssertions.ContainsTextOptions SLOW = new LocatorAssertions.ContainsTextOptions().setTimeout(30_000);
    static final List<String> PAGES = List.of("#/", "#/iam", "#/iam/users", "#/iam/roles", "#/iam/service-accounts",
        "#/iam/policies", "#/iam/audit", "#/compute", "#/storage", "#/network", "#/monitoring", "#/usage", "#/settings");
    static Playwright playwright;
    static Browser browser;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        PostgresSupport.register(registry);
        registry.add("asaa.cloud.oidc.issuer-uri", IDP::issuer);
        registry.add("asaa.cloud.oidc.jwk-set-uri", IDP::jwkSetUri);
        // One test opens every page at three widths, more than a person does in a minute.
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
    void policyFormSavesRulesKeepsUnlistedSettingsAndRestoresTheDefault() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context, "Olga");
            createOrganizationAndProject(page);
            ConsoleDialogs.acceptAll(page);
            open(page, "#/iam/policies");
            assertThat(page.locator("#policy-summary")).containsText("The default policy applies");

            // Saving an untouched form keeps the default's settings: no rule appears by accident.
            click(page, "Save policy");
            assertThat(page.locator("#toast")).containsText("Access policy saved");
            assertThat(page.locator("#policy-summary")).containsText("No restrictions");
            assertThat(policyJson(page)).isEqualTo("{\"approvalTtlHours\":72}");

            page.locator("#policy-types").getByLabel("Public IP address").uncheck();
            page.fill("#policy-max-vcpus", "4");
            page.fill("#policy-approval-vcpus", "2");
            click(page, "Save policy");
            assertThat(page.locator("#policy-json")).hasValue(Pattern.compile("\"maxVcpusPerVm\": 4"));
            assertThat(page.locator("#policy-summary")).containsText("Custom policy");
            assertThat(policyJson(page)).isEqualTo("{\"allowedTypes\":[\"compute.vm\",\"storage.bucket\",\"network.vpc\","
                + "\"network.subnet\",\"network.firewall-rule\"],\"maxVcpusPerVm\":4,\"approval\":{\"always\":false,\"types\":[],\"vcpusAbove\":2},\"approvalTtlHours\":72}");

            // A value outside the API's range is stopped in the form and stays there to be corrected.
            page.fill("#policy-max-memory", "65");
            click(page, "Save policy");
            assertThat((Boolean) page.evaluate("() => document.getElementById('policy-max-memory').validity.rangeOverflow")).isTrue();
            assertThat(page.locator("#policy-max-memory")).hasValue("65");
            assertThat(policyJson(page)).doesNotContain("65");

            // The JSON editor edits the same policy, and its error is shown next to it.
            page.locator("#policy-advanced summary").click();
            page.fill("#policy-json", "{\"approvalTtlHours\": 0}");
            click(page, "Save JSON");
            assertThat(page.locator("#policy-json-error")).containsText("approvalTtlHours must be between 1 and 720");
            assertThat(page.locator("#policy-json")).hasValue("{\"approvalTtlHours\": 0}");
            page.fill("#policy-json", "{\"approvalTtlHours\": 24, \"approval\": {\"always\": true}}");
            click(page, "Save JSON");
            assertThat(page.locator("#policy-ttl")).hasValue("24");
            assertThat(page.locator("#policy-always")).isChecked();
            assertThat(page.locator("#policy-some")).isHidden();

            click(page, "Restore default");
            assertThat(page.locator("#policy-ttl")).hasValue("");
            assertThat(page.locator("#policy-always")).not().isChecked();
        }
    }

    @Test
    void approvalPowerNetworkingUsageAndAuditForAnOwnerAnAdminAndAViewer() {
        try (BrowserContext owners = browser.newContext(); BrowserContext admins = browser.newContext();
             BrowserContext viewers = browser.newContext()) {
            Page admin = signIn(admins, "Adam");
            Page viewer = signIn(viewers, "Vera");
            Page page = signIn(owners, "Olga");
            createOrganizationAndProject(page);
            ConsoleDialogs.acceptAll(page);
            addMember(page, admin, "ADMIN");
            addMember(page, viewer, "VIEWER");
            assertThat(page.evaluate("""
                async () => (await apiFetch(orgPath() + '/policy', { method: 'PUT', headers: { 'Content-Type': 'application/json' },
                  body: JSON.stringify({ approval: { vcpusAbove: 2 } }) })).status""")).isEqualTo(200);

            // Networking: labelled as simulated, described in words.
            open(page, "#/network");
            assertThat(page.locator("#simulated-note")).isVisible();
            page.fill("#resource-name", "net-1");
            click(page, "Create resource");
            assertThat(page.locator("#toast")).containsText("net-1 is being created (simulated)");
            assertThat(page.locator("#resource-list")).containsText("Active", SLOW);
            click(page, "New resource"); // the form closed after the first network
            page.selectOption("#resource-type", "network.firewall-rule");
            page.fill("#resource-name", "web-in");
            page.fill("#spec-network", "net-1");
            page.fill("#spec-portFrom", "443");
            page.fill("#spec-portTo", "443");
            page.fill("#spec-source", "0.0.0.0/0");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("allow incoming tcp port 443 from anywhere on net-1", SLOW);

            // A machine over the threshold waits; the requester cannot approve it, another admin can.
            open(page, "#/compute");
            assertThat(page.locator("#resource-type-field")).isHidden();
            page.fill("#resource-name", "big-1");
            page.selectOption("#spec-image", "debian-13");
            page.fill("#spec-vcpus", "4");
            click(page, "Create resource");
            assertThat(page.locator("#toast")).containsText("waits for an admin's approval");
            assertThat(page.locator("#resource-list")).containsText("Waiting for approval");
            assertThat(page.locator("#approval-list")).containsText("Another admin must decide");
            assertThat(page.locator("#approval-list button")).hasCount(0);

            admin.evaluate("() => loadSignedInView()");
            open(admin, "#/compute");
            click(admin, "Approve big-1");
            assertThat(admin.locator("#toast")).containsText("Request approved");
            assertThat(admin.locator("#resource-list")).containsText("Active", SLOW);
            assertThat(admin.locator("#resource-list")).containsText("4 vCPUs · 2 GiB memory · 20 GiB disk · debian-13");
            assertThat(admin.locator("#resource-list")).containsText("Simulated");

            // Power: stop, then start is offered; the page says that nothing real happens.
            open(page, "#/network");
            open(page, "#/compute");
            click(page, "Stop big-1");
            assertThat(page.locator("#resource-list")).containsText("stopped", SLOW);
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Details of big-1")).click();
            assertThat(page.locator("#instance-sim")).isVisible();
            assertThat(page.locator("#instance-facts")).containsText("Stopped (simulated)");
            assertThat(page.locator("#instance-ops")).containsText("Stop");
            assertThat(page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Start big-1"))).isVisible();

            // Usage: simulated lines are labelled, never counted as real, and nothing has a price.
            open(page, "#/usage");
            assertThat(page.locator("#usage-table tbody tr")).hasCount(3);
            assertThat(page.locator("#usage-table tbody")).containsText("Virtual machine");
            assertThat(page.locator("#usage-table .sim")).hasCount(3);
            assertThat(page.locator("#usage-stats .stat").nth(1)).containsText("Real hours0");
            assertThat(page.locator("#usage-range")).containsText("nothing is charged");
            page.selectOption("#usage-period", "last-month");
            assertThat(page.locator("#usage-empty")).containsText("Nothing existed in this period");
            assertThat(page.locator("#usage-table-wrap")).isHidden();

            // Viewer: reads, gets no create or decision buttons, and is told which pages are for admins.
            viewer.evaluate("() => loadSignedInView()");
            open(viewer, "#/compute");
            assertThat(viewer.locator("#resource-list")).containsText("big-1");
            assertThat(viewer.locator("#resource-form")).isHidden();
            assertThat(viewer.locator("#project-new")).isHidden();
            assertThat(viewer.locator("#resource-list button")).hasCount(0);
            for (String adminOnly : List.of("#/usage", "#/iam/audit")) {
                open(viewer, adminOnly);
                assertThat(viewer.locator("#iam-admin-note")).isVisible();
                assertThat(viewer.locator("#usage-section")).isHidden();
                assertThat(viewer.locator("#iam-audit")).isHidden();
            }
            // A slow page that finishes after the person moved on must not blank the page they are now on.
            assertThat(viewer.evaluate("""
                async () => {
                  const real = loadResources;
                  let finish;
                  loadResources = () => new Promise(resolve => { finish = resolve; });
                  history.replaceState(null, '', '#/network');
                  const slow = applyRoute(true);
                  history.replaceState(null, '', '#/usage');
                  await applyRoute();
                  loadResources = real;
                  finish();
                  await slow;
                  return document.getElementById('iam-admin-note').hidden;
                }""")).isEqualTo(false);
            open(viewer, "#/iam/policies");
            assertThat(viewer.locator("#policy-summary")).containsText("approval needed for more than 2 vCPUs");
            assertThat(viewer.locator("#policy-form")).isHidden();
            assertThat(viewer.locator("#policy-advanced")).isHidden();

            // Audit: words and names first, the API's code kept underneath, the refused attempt marked.
            assertThat(viewer.evaluate("async () => (await apiFetch(orgPath() + '/usage')).status")).isEqualTo(403);
            open(page, "#/iam/audit");
            Locator audit = page.locator("#audit-table tbody");
            assertThat(audit).containsText("Approved a request");
            assertThat(audit).containsText("approval.approve");
            assertThat(audit).containsText("Machine stopped");
            assertThat(audit.locator("tr", new Locator.LocatorOptions().setHasText("usage.read")).first()).containsText("Denied");
            assertThat(audit).containsText("Project Web");
        }
    }

    @Test
    void longIdsAndChecksumsAreReadableWithoutAMouse() {
        try (BrowserContext context = browser.newContext(new Browser.NewContextOptions().setHasTouch(true).setViewportSize(375, 800))) {
            Page page = signIn(context, "Olga");
            createOrganizationAndProject(page);
            String userId = (String) page.evaluate("() => workspace.me.id");

            // Closed until asked for; opened from the keyboard.
            open(page, "#/iam/users");
            Locator member = page.locator("#member-list li").first();
            assertThat(member.locator("code")).isHidden();
            member.getByText("Details", new Locator.GetByTextOptions().setExact(true)).press("Enter");
            assertThat(member.locator("code")).isVisible();
            assertThat(member.locator("code")).hasText(userId);
            assertThat(member.locator("summary")).hasAttribute("aria-label", Pattern.compile("Details of olga-.*"));
            // The copy button copies, or selects the text where the browser blocks the clipboard.
            member.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Copy")).tap();
            assertThat(member.locator("details button")).hasText(Pattern.compile("Copied|Selected: copy it by hand"));

            // A file's whole checksum, opened by touch.
            open(page, "#/storage");
            page.fill("#resource-name", "files");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", SLOW);
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Open bucket files").setExact(true)).click();
            page.setInputFiles("#upload-file", new FilePayload("a.txt", "text/plain", "abc".getBytes()));
            click(page, "Upload");
            Locator file = page.locator("#object-list li").first();
            file.locator("summary").tap();
            assertThat(file.locator("code")).isVisible();
            assertThat(file.locator("code")).hasText("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");

            // The audit log keeps names in the row and the whole id one tap away.
            open(page, "#/iam/audit");
            Locator event = page.locator("#audit-table tbody tr", new Page.LocatorOptions().setHasText("storage.object.put"));
            event.locator("summary").tap();
            assertThat(event.locator("details code")).isVisible();
            assertThat(event.locator("details code")).hasText(Pattern.compile("[0-9a-f-]{36}.*"));
            assertThat(((Number) page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")).intValue())
                .isLessThanOrEqualTo(0);
        }
    }

    @Test
    void theEnvironmentLabelIsWhatTheServerReports() {
        try (BrowserContext context = browser.newContext()) {
            Page page = context.newPage();
            page.navigate("http://localhost:" + port + "/");
            assertThat(page.locator("#environment-badge")).isVisible();
            assertThat(page.locator("#environment")).hasText("local development");

            page.route("**/api/v1/platform/overview", route -> {
                var response = route.fetch();
                route.fulfill(new Route.FulfillOptions().setResponse(response)
                    .setBody(response.text().replace("local-development", "hosted-preview")));
            });
            page.reload();
            assertThat(page.locator("#environment")).hasText("hosted preview");
            assertThat(page.locator("footer")).containsText("Not for production workloads");

            // No answer from the server (it may be starting): claim nothing.
            page.unroute("**/api/v1/platform/overview");
            page.route("**/api/v1/platform/overview", route -> route.abort());
            page.reload();
            assertThat(page.locator("#updated")).hasText("Not available");
            assertThat(page.locator("#environment-badge")).isHidden();
        }
    }

    @Test
    void createFormsOpenOnRequestAndSuggestAShortId() {
        try (BrowserContext context = browser.newContext()) {
            Page page = signIn(context, "Rena");
            assertThat(page.locator("#org-new")).isHidden();
            page.fill("#org-name", "Café & Söhne 2");
            assertThat(page.locator("#org-slug")).hasValue("cafe-sohne-2");
            page.fill("#org-slug", "rena-" + suffix());
            page.fill("#org-name", "Rena Org");
            assertThat(page.locator("#org-slug")).hasValue(Pattern.compile("rena-.*"));
            click(page, "Create organization");
            assertThat(page.locator("#toast")).containsText("Organization Rena Org created");
            assertThat(page.locator("#org-form")).isHidden();

            open(page, "#/settings");
            Locator toggle = page.locator("#org-new");
            assertThat(toggle).hasAttribute("aria-expanded", "false");
            toggle.click();
            assertThat(toggle).hasAttribute("aria-expanded", "true");
            assertThat(page.locator("#org-name")).isFocused();
            // The new organization becomes the selected one.
            page.fill("#org-name", "Second Org");
            page.fill("#org-slug", "second-" + suffix());
            click(page, "Create organization");
            assertThat(page.locator("#ws-org option:checked")).containsText("Second Org");
            assertThat(page.locator("#project-form")).isVisible();
        }
    }

    @Test
    void noPageScrollsSidewaysOrBreaksForAnOwnerAndANewPerson() {
        try (BrowserContext owners = browser.newContext(); BrowserContext others = browser.newContext()) {
            Page owner = signIn(owners, "Olga");
            createOrganizationAndProject(owner);
            Page newcomer = signIn(others, "Nina");
            for (Page page : List.of(owner, newcomer)) {
                List<String> problems = new ArrayList<>();
                page.onPageError(problems::add);
                page.onConsoleMessage(message -> {
                    if ("error".equals(message.type())) {
                        problems.add(message.text());
                    }
                });
                for (String hash : PAGES) {
                    open(page, hash);
                    page.waitForLoadState(com.microsoft.playwright.options.LoadState.NETWORKIDLE);
                    for (int width : List.of(320, 375, 1280)) {
                        page.setViewportSize(width, 800);
                        Object overflow = page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth");
                        assertThat(((Number) overflow).intValue()).as(hash + " at " + width + " px").isLessThanOrEqualTo(0);
                    }
                    Object small = page.evaluate("""
                        () => [...document.querySelectorAll('body *')].filter(e => e.checkVisibility()
                          && [...e.childNodes].some(n => n.nodeType === 3 && n.data.trim())
                          && parseFloat(getComputedStyle(e).fontSize) < 12).map(e => e.textContent.trim())""");
                    assertThat((List<?>) small).as("text under 12 px on " + hash).isEmpty();
                }
                assertThat(problems).as("script and Content Security Policy errors").isEmpty();
            }
            open(newcomer, "#/usage");
            assertThat(newcomer.locator("#org-needed")).isVisible();
            assertThat(newcomer.locator("#iam-admin-note")).isHidden();
        }
    }

    private static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private Page signIn(BrowserContext context, String name) {
        String id = name.toLowerCase() + "-" + suffix();
        Page page = context.newPage();
        IDP.nextSignIn(new FakeOidcProvider.User(id, id + "@example.test", name));
        page.navigate("http://localhost:" + port + "/");
        click(page, "Sign in");
        assertThat(page.locator("#signed-in-user")).hasText(id + "@example.test");
        assertThat(page.locator("#org-section")).isVisible();
        return page;
    }

    private static void click(Page page, String button) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(button).setExact(true)).click();
    }

    private static void open(Page page, String hash) {
        page.evaluate("h => { location.hash = h; }", hash);
    }

    private static void createOrganizationAndProject(Page page) {
        page.fill("#org-slug", "pages-" + suffix());
        page.fill("#org-name", "Pages Org");
        click(page, "Create organization");
        assertThat(page.locator("#project-form")).isVisible();
        page.fill("#project-name", "Web");
        page.fill("#project-slug", "web");
        click(page, "Create project");
        assertThat(page.locator("#ws-project option:checked")).hasText("Web · web");
    }

    private static void addMember(Page owner, Page member, String role) {
        String userId = (String) member.evaluate("() => workspace.me.id");
        Object status = owner.evaluate("""
            async ([user, role]) => (await apiFetch(orgPath() + '/members/' + user, { method: 'PUT',
              headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ role }) })).status""", List.of(userId, role));
        assertThat(status).isEqualTo(200);
    }

    /** The stored policy without its empty settings, straight from the API. */
    private static String policyJson(Page page) {
        return (String) page.evaluate(
            "async () => JSON.stringify(withoutNulls((await (await apiFetch(orgPath() + '/policy')).json()).policy))");
    }
}
