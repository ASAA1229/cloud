package com.asaa.cloud.console;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.asaa.cloud.PostgresSupport;
import com.asaa.cloud.provisioning.ProviderAdapter;
import com.asaa.cloud.provisioning.oci.TestOci;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.options.AriaRole;

/**
 * The console with the Oracle Cloud adapter connected to a fake Oracle server: resources carry their provider's name,
 * the form asks for what the provider needs, and only an organization on the operator's list gets it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "asaa.cloud.provisioning.operations.poll-interval=PT0.05S",
    "asaa.cloud.provisioning.operations.backoff-base=PT0.05S"})
class OracleConsoleE2EIT {

    static final FakeOidcProvider IDP = FakeOidcProvider.start().profileOnlyInIdToken();
    static final LocatorAssertions.ContainsTextOptions SLOW = new LocatorAssertions.ContainsTextOptions().setTimeout(30_000);
    static final String KEY = "ssh-ed25519 " + "A".repeat(68) + " me@laptop";
    static Playwright playwright;
    static Browser browser;

    @LocalServerPort
    int port;

    @TestConfiguration
    static class Oracle {
        @Bean
        ProviderAdapter oracleAtFakeServer() {
            return TestOci.provider();
        }
    }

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
        playwright.close();
        IDP.close();
    }

    private static void click(Page page, String name) {
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName(name).setExact(true)).click();
    }

    private static void open(Page page, String route) {
        page.evaluate("async hash => { history.replaceState(null, '', hash); await applyRoute(); }", route);
    }

    private static void create(Page page, String type, String name) {
        if (!page.locator("#resource-form").isVisible()) {
            click(page, "New resource");
        }
        page.selectOption("#resource-type", type);
        page.fill("#resource-name", name);
    }

    @Test
    void aListedOrganizationCreatesARealMachineAndSeesItsProvider() {
        try (BrowserContext context = browser.newContext()) {
            Page page = context.newPage();
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            IDP.nextSignIn(new FakeOidcProvider.User("olga-" + suffix, "olga-" + suffix + "@example.test", "Olga"));
            page.navigate("http://localhost:" + port + "/");
            click(page, "Sign in");
            assertThat(page.locator("#org-section")).isVisible();
            String org = (String) page.evaluate("""
                async suffix => {
                  const send = (path, body) => apiFetch(path, { method: 'POST', headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify(body) }).then(r => r.json());
                  const org = await send('/api/v1/organizations', { slug: 'org-' + suffix, name: 'Org' });
                  await send('/api/v1/organizations/' + org.id + '/projects', { slug: 'web-' + suffix, name: 'Web' });
                  await loadSignedInView();
                  return org.id;
                }""", suffix);
            ConsoleDialogs.acceptAll(page);

            // Not on the list: still the simulator, and an admin is told why.
            open(page, "#/compute");
            assertThat(page.locator("#simulated-note")).isVisible();
            assertThat(page.locator("#simulated-setup")).containsText("not for this organization");
            assertThat(page.locator("#spec-sshPublicKey")).isHidden();

            TestOci.allow(org);
            page.evaluate("async () => { workspace.types = null; await loadResources(); }");
            open(page, "#/network");
            assertThat(page.locator("#simulated-note")).isHidden();
            create(page, "network.vpc", "net-1");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list")).containsText("Active", SLOW);
            assertThat(page.locator("#resource-list .provider-tag")).hasText("Oracle Cloud");
            create(page, "network.subnet", "sub-1");
            page.fill("#spec-network", "net-1");
            page.fill("#spec-cidr", "10.0.1.0/24");
            click(page, "Create resource");
            assertThat(page.locator("#resource-list li", new Page.LocatorOptions().setHasText("sub-1"))).containsText("Active", SLOW);

            open(page, "#/compute");
            page.fill("#resource-name", "web-1");
            page.fill("#spec-subnet", "sub-1");
            page.fill("#spec-sshPublicKey", KEY);
            click(page, "Create resource");
            assertThat(page.locator("#toast")).hasText("web-1 is being created.");
            assertThat(page.locator("#resource-list")).containsText("203.0.113.7", SLOW);
            assertThat(page.locator("#resource-list")).not().containsText("Simulated");
            assertThat(TestOci.machines()).isEqualTo(1);

            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Details of web-1")).click();
            assertThat(page.locator("#instance-facts")).containsText("Oracle Cloud");
            assertThat(page.locator("#instance-facts")).containsText("ssh ubuntu@203.0.113.7");
            assertThat(page.locator("#instance-sim")).isHidden();
            assertThat(((Number) page.evaluate("() => document.documentElement.scrollWidth - window.innerWidth")).intValue())
                .isLessThanOrEqualTo(0);

            open(page, "#/compute");
            click(page, "Delete web-1");
            assertThat(page.locator("#resource-list")).containsText("No resources of this kind", SLOW);
            assertThat(TestOci.machines()).isZero();
        }
    }

    @Test
    void aMachineWithoutFreeCapacityIsShownAsWaitingAndCanBeDeleted() {
        TestOci.noCapacity(true);
        try (BrowserContext context = browser.newContext()) {
            Page page = context.newPage();
            String suffix = UUID.randomUUID().toString().substring(0, 8);
            IDP.nextSignIn(new FakeOidcProvider.User("wanda-" + suffix, "wanda-" + suffix + "@example.test", "Wanda"));
            page.navigate("http://localhost:" + port + "/");
            click(page, "Sign in");
            assertThat(page.locator("#org-section")).isVisible();
            String org = (String) page.evaluate("""
                async suffix => (await (await apiFetch('/api/v1/organizations', { method: 'POST',
                  headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ slug: 'org-' + suffix, name: 'Org' }) })).json()).id
                """, suffix);
            TestOci.allow(org);
            page.evaluate("""
                async ([org, suffix, key]) => {
                  const send = (path, body) => apiFetch(path, { method: 'POST', headers: { 'Content-Type': 'application/json',
                    'Idempotency-Key': crypto.randomUUID() }, body: JSON.stringify(body) }).then(r => r.json());
                  const base = '/api/v1/organizations/' + org + '/projects';
                  const project = await send(base, { slug: 'web-' + suffix, name: 'Web' });
                  const resources = base + '/' + project.id + '/resources';
                  const active = async body => {
                    const id = (await send(resources, body)).id;
                    while ((await (await apiFetch(resources + '/' + id)).json()).state !== 'ACTIVE') await new Promise(r => setTimeout(r, 100));
                  };
                  await active({ type: 'network.vpc', name: 'net-1' });
                  await active({ type: 'network.subnet', name: 'sub-1', spec: { network: 'net-1', cidr: '10.0.1.0/24' } });
                  await send(resources, { type: 'compute.vm', name: 'web-1', spec: { subnet: 'sub-1', sshPublicKey: key } });
                  await loadSignedInView();
                }""", java.util.List.of(org, suffix, KEY));
            ConsoleDialogs.acceptAll(page);
            open(page, "#/compute");
            assertThat(page.locator("#resource-list .state")).hasText("Waiting for a free machine",
                new LocatorAssertions.HasTextOptions().setTimeout(30_000));
            assertThat(page.locator("#resource-list")).containsText("next try at about");
            assertThat(page.locator("#resource-list")).containsText("no free machine of this kind available right now");
            page.getByRole(AriaRole.LINK, new Page.GetByRoleOptions().setName("Details of web-1")).click();
            assertThat(page.locator("#instance-facts")).containsText("keeps trying until");
            open(page, "#/compute");
            click(page, "Delete web-1");
            assertThat(page.locator("#resource-list")).containsText("No resources of this kind", SLOW);
        } finally {
            TestOci.noCapacity(false);
        }
    }
}
