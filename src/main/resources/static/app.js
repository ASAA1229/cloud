const SVG_NS = "http://www.w3.org/2000/svg";
const SERVICE_ICONS = { identity: "i-identity", compute: "i-compute", storage: "i-storage", network: "i-network", observability: "i-observability" };

function icon(id) {
  const svg = document.createElementNS(SVG_NS, "svg");
  svg.setAttribute("aria-hidden", "true");
  const use = document.createElementNS(SVG_NS, "use");
  use.setAttribute("href", "#" + id);
  svg.append(use);
  return svg;
}

function setText(id, value) {
  const element = document.getElementById(id);
  if (element) element.textContent = value;
}

// Status values come from the server (ServiceStatusService); the console only renders them.
const STATUS_LABELS = {
  operational: "Operational", degraded: "Degraded", unavailable: "Unavailable",
  configuration_required: "Configuration required", planned: "Planned"
};
// Short forms for the navigation; "Operational" is the normal case and shows no badge there.
const NAV_STATUS_LABELS = { ...STATUS_LABELS, configuration_required: "Needs setup" };
const SERVICE_ROUTES = { identity: "#/iam", compute: "#/compute", storage: "#/storage", network: "#/network", observability: "#/monitoring" };

/** Codes from the API in plain words: AWAITING_APPROVAL -> "Waiting for approval", MEMBER -> "Member". */
const CODE_LABELS = { AWAITING_APPROVAL: "Waiting for approval", WAITING_FOR_CAPACITY: "Waiting for a free machine" };

function plain(code) {
  if (!code) return "–";
  const words = String(code).replace(/_/g, " ").toLowerCase();
  return CODE_LABELS[code] || words.charAt(0).toUpperCase() + words.slice(1);
}

let toastTimer = null;

/** Confirms a finished action; read out by screen readers. Errors stay next to the form they belong to. */
function notify(message) {
  const toast = document.getElementById("toast");
  toast.textContent = message;
  toast.classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    toast.classList.remove("show");
    toast.textContent = "";
  }, 6000);
}

/** One limit with a bar: name, "3 of 5 used", and a warning in words when it is nearly or fully used. */
function limitMeter(label, used, limit, text) {
  const wrap = document.createElement("div");
  const share = limit > 0 ? used / limit : 1;
  wrap.className = "limit" + (share >= 1 ? " is-full" : share >= 0.8 ? " is-near" : "");
  const name = document.createElement("span");
  name.className = "limit-name";
  name.textContent = label;
  const value = document.createElement("span");
  value.className = "limit-value";
  value.textContent = text + (share >= 1 ? " · limit reached" : share >= 0.8 ? " · nearly full" : "");
  const bar = document.createElement("progress");
  bar.max = Math.max(limit, 1);
  bar.value = Math.min(used, bar.max);
  bar.setAttribute("aria-label", label);
  wrap.append(name, value, bar);
  return wrap;
}

function statusPill(status) {
  const pill = document.createElement("span");
  pill.className = "pill status status-" + status;
  pill.textContent = STATUS_LABELS[status] || status;
  return pill;
}

function checkList(checks) {
  const list = document.createElement("ul");
  list.className = "checks";
  (checks || []).forEach(check => {
    const item = document.createElement("li");
    item.className = check.passed ? "pass" : (check.kind === "ADVISORY" ? "advisory" : "fail");
    const name = document.createElement("strong");
    name.textContent = (check.passed ? "Pass" : (check.kind === "ADVISORY" ? "Note" : "Fail")) + ": " + check.name;
    const detail = document.createElement("span");
    detail.textContent = check.detail;
    item.append(name, detail);
    list.append(item);
  });
  return list;
}

function serviceCard(service) {
  const live = service.status === "operational";
  const card = document.createElement("article");
  card.className = "card service-card" + (live ? " is-live" : "");
  card.dataset.serviceId = service.id;
  const top = document.createElement("div");
  top.className = "service-top";
  const badge = document.createElement("span");
  badge.className = "service-icon";
  badge.append(icon(SERVICE_ICONS[service.id] || "i-overview"));
  top.append(badge, statusPill(service.status));
  const body = document.createElement("div");
  body.className = "service-body";
  const title = document.createElement("h3");
  const link = document.createElement("a");
  link.href = SERVICE_ROUTES[service.id] || "#/";
  link.textContent = service.name;
  title.append(link);
  const detail = document.createElement("p");
  detail.textContent = service.summary || "";
  body.append(title, detail);
  if (service.simulated) {
    const sim = document.createElement("span");
    sim.className = "sim";
    sim.textContent = "Simulated";
    sim.title = "Only the local simulator provides this service: nothing real runs";
    body.append(sim);
  }
  const more = document.createElement("details");
  const summary = document.createElement("summary");
  const failed = (service.checks || []).filter(c => !c.passed && c.kind !== "ADVISORY").length;
  summary.textContent = failed ? "Checks (" + failed + " to fix)" : "Checks (all pass)";
  more.append(summary, checkList(service.checks));
  card.append(top, body, more);
  return card;
}

function renderNavStatuses(services) {
  services.forEach(service => {
    const badge = document.querySelector("[data-status-for='" + service.id + "']");
    if (!badge) return;
    badge.textContent = service.simulated ? "Simulated" : (NAV_STATUS_LABELS[service.status] || service.status);
    badge.className = "nav-status status-" + service.status;
    badge.hidden = service.status === "operational" && !service.simulated;
  });
}

/** Why compute is still simulated and what an operator must set: the server's own words, shown to admins. */
function rememberSetupHint(services) {
  const compute = services.find(s => s.id === "compute");
  if (!compute) return;
  workspace.setupHint = compute.simulated ? compute.summary
    : "A real provider is connected, but not for this organization (ASAA_OCI_ALLOWED_ORGANIZATIONS on the server).";
}

async function loadOverview() {
  const target = document.getElementById("services");
  const updated = document.getElementById("updated");
  try {
    const response = await fetch("/api/v1/platform/overview", { headers: { Accept: "application/json" } });
    if (!response.ok) throw new Error("Platform API returned " + response.status);
    const data = await response.json();
    const services = Array.isArray(data.services) ? data.services : [];
    if (services.length === 0) {
      const empty = document.createElement("p");
      empty.className = "empty";
      empty.textContent = "No platform services are registered yet.";
      target.replaceChildren(empty);
    } else {
      target.replaceChildren(...services.map(serviceCard));
    }
    renderNavStatuses(services);
    rememberSetupHint(services);
    const simulated = services.filter(service => service.simulated).map(service => service.name);
    if (simulated.length) {
      setText("hero-text", "Organize people and projects, store files, and try out virtual machines and networks. "
        + simulated.join(" and ") + (simulated.length > 1 ? " are" : " is") + " simulated: nothing real runs there.");
    }
    const available = services.filter(service => service.status === "operational").length;
    setText("stat-total", String(services.length));
    setText("stat-available", String(available));
    setText("stat-planned", String(services.length - available));
    if (data.release) setText("release", data.release);
    if (data.environment) {
      setText("environment", data.environment.replace(/-/g, " "));
      document.getElementById("environment-badge").hidden = false;
    }
    updated.textContent = "Updated " + new Date(data.generatedAt).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", timeZoneName: "short" });
    updated.title = utcText(data.generatedAt);
  } catch (error) {
    const empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "The platform status could not be loaded. The server may still be starting: reload this page in a minute.";
    target.replaceChildren(empty);
    updated.textContent = "Not available";
    console.error(error);
  }
}

// Phone and tablet navigation drawer.
function setNavigation(open) {
  document.body.classList.toggle("nav-open", open);
  document.getElementById("scrim").hidden = !open;
  document.getElementById("nav-open").setAttribute("aria-expanded", String(open));
  if (open) document.getElementById("nav-close").focus();
}
document.getElementById("nav-open").addEventListener("click", () => setNavigation(true));
document.getElementById("nav-close").addEventListener("click", () => setNavigation(false));
document.getElementById("scrim").addEventListener("click", () => setNavigation(false));
document.addEventListener("keydown", event => { if (event.key === "Escape" && document.body.classList.contains("nav-open")) setNavigation(false); });

loadOverview();

// ---------------------------------------------------------------------------------------------
// Sign-in: OpenID Connect authorization code flow with PKCE (S256) against the ASAA Cloud realm.
// Tokens live only in this page's memory (never localStorage/sessionStorage). sessionStorage holds
// only the one-time PKCE verifier/state/nonce during the redirect and a "was signed in" flag, so a
// reload can silently resume the identity provider session (prompt=none) without a password.
// ---------------------------------------------------------------------------------------------
const PKCE_KEY = "asaa.cloud.pkce";
const SIGNED_IN_KEY = "asaa.cloud.signedIn";
const auth = { config: null, accessToken: null, refreshToken: null, idToken: null, refreshTimer: null };

function base64Url(bytes) {
  let binary = "";
  bytes.forEach(b => { binary += String.fromCharCode(b); });
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function randomString(byteLength) {
  const bytes = new Uint8Array(byteLength);
  crypto.getRandomValues(bytes);
  return base64Url(bytes);
}

async function pkceChallenge(verifier) {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(verifier));
  return base64Url(new Uint8Array(digest));
}

function decodeJwtPayload(token) {
  const part = token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/");
  return JSON.parse(decodeURIComponent(Array.from(atob(part), c => "%" + c.charCodeAt(0).toString(16).padStart(2, "0")).join("")));
}

function redirectUri() {
  return window.location.origin + "/";
}

function showAuthError(message) {
  const box = document.getElementById("auth-error");
  box.textContent = message;
  box.hidden = !message;
}

async function startSignIn(silent) {
  const verifier = randomString(48);
  const state = randomString(24);
  const nonce = randomString(24);
  sessionStorage.setItem(PKCE_KEY, JSON.stringify({ verifier, state, nonce, silent: Boolean(silent), hash: window.location.hash }));
  const params = new URLSearchParams({
    response_type: "code",
    client_id: auth.config.clientId,
    redirect_uri: redirectUri(),
    scope: auth.config.scope,
    state,
    nonce,
    code_challenge: await pkceChallenge(verifier),
    code_challenge_method: "S256"
  });
  if (auth.config.audience) params.set("audience", auth.config.audience);
  if (silent) params.set("prompt", "none");
  window.location.assign(auth.config.authorizationEndpoint + "?" + params.toString());
}

async function tokenRequest(form) {
  const response = await fetch(auth.config.tokenEndpoint, {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams(form)
  });
  if (!response.ok) throw new Error("Token request failed (" + response.status + ")");
  return response.json();
}

function storeTokens(tokens) {
  auth.accessToken = tokens.access_token;
  auth.refreshToken = tokens.refresh_token || auth.refreshToken;
  auth.idToken = tokens.id_token || auth.idToken;
  clearTimeout(auth.refreshTimer);
  const refreshInMs = Math.max(10, (tokens.expires_in || 60) - 30) * 1000;
  auth.refreshTimer = setTimeout(() => refreshTokens().catch(() => signedOutLocally("Your session ended. Please sign in again.")), refreshInMs);
}

async function refreshTokens() {
  if (!auth.refreshToken) throw new Error("No refresh token");
  storeTokens(await tokenRequest({ grant_type: "refresh_token", refresh_token: auth.refreshToken, client_id: auth.config.clientId }));
}

/** Returns true when the page was loaded as a sign-in callback and was handled. */
async function handleCallback() {
  const params = new URLSearchParams(window.location.search);
  if (!params.has("state") || (!params.has("code") && !params.has("error"))) return false;
  const pending = JSON.parse(sessionStorage.getItem(PKCE_KEY) || "null");
  sessionStorage.removeItem(PKCE_KEY);
  // Back to the console page the sign-in (or a reload) started from.
  window.history.replaceState({}, document.title, "/" + ((pending && pending.hash) || ""));
  if (!pending || pending.state !== params.get("state")) {
    showAuthError("Sign-in could not be verified (state mismatch). Please try again.");
    return true;
  }
  if (params.has("error")) {
    sessionStorage.removeItem(SIGNED_IN_KEY);
    if (!(pending.silent && ["login_required", "interaction_required", "consent_required"].includes(params.get("error")))) {
      showAuthError("Sign-in did not finish (" + params.get("error").replace(/_/g, " ") + "). Please try again.");
    }
    return true;
  }
  const tokens = await tokenRequest({
    grant_type: "authorization_code",
    code: params.get("code"),
    redirect_uri: redirectUri(),
    client_id: auth.config.clientId,
    code_verifier: pending.verifier
  });
  if (!tokens.id_token || decodeJwtPayload(tokens.id_token).nonce !== pending.nonce) {
    showAuthError("Sign-in could not be verified (nonce mismatch). Please try again.");
    return true;
  }
  storeTokens(tokens);
  sessionStorage.setItem(SIGNED_IN_KEY, "1");
  return true;
}

async function apiFetch(path, options = {}, retried = false) {
  const response = await fetch(path, {
    ...options,
    headers: { ...(options.headers || {}), Authorization: "Bearer " + auth.accessToken, Accept: "application/json" }
  });
  if (response.status === 401 && !retried && auth.refreshToken) {
    await refreshTokens();
    return apiFetch(path, options, true);
  }
  return response;
}

function signOut() {
  const idToken = auth.idToken;
  signedOutLocally("");
  const params = new URLSearchParams({ client_id: auth.config.clientId, post_logout_redirect_uri: redirectUri() });
  if (idToken) params.set("id_token_hint", idToken);
  window.location.assign(auth.config.endSessionEndpoint + "?" + params.toString());
}

function signedOutLocally(message) {
  clearTimeout(auth.refreshTimer);
  auth.accessToken = auth.refreshToken = auth.idToken = null;
  auth.profileSynced = false;
  sessionStorage.removeItem(SIGNED_IN_KEY);
  document.getElementById("org-section").hidden = true;
  document.getElementById("workspace-section").hidden = true;
  document.getElementById("context-section").hidden = true;
  document.getElementById("my-invitations").hidden = true;
  clearTimeout(workspace.pollTimer);
  resetServiceAccounts();
  hidePageSections();
  renderAccount(null);
  showAuthError(message);
  applyRoute();
}

function button(label, onClick, secondary) {
  const b = document.createElement("button");
  b.type = "button";
  b.textContent = label;
  if (secondary) b.className = "secondary";
  b.addEventListener("click", onClick);
  return b;
}

function renderAccount(me) {
  const account = document.getElementById("account");
  if (!auth.config || !auth.config.authEnabled) {
    const note = document.createElement("span");
    note.className = "muted";
    note.textContent = "Sign-in not configured";
    account.replaceChildren(note);
    return;
  }
  if (!me) {
    account.replaceChildren(button("Sign in", () => startSignIn(false)));
    return;
  }
  const label = me.email || me.displayName || "Signed in";
  const avatar = document.createElement("span");
  avatar.className = "avatar";
  avatar.setAttribute("aria-hidden", "true");
  avatar.title = label;
  avatar.textContent = (me.displayName || me.email || "?").trim().charAt(0);
  const who = document.createElement("span");
  who.className = "who";
  who.id = "signed-in-user";
  who.textContent = label;
  account.replaceChildren(avatar, who, button("Sign out", signOut, true));
}

/** The create form of an organization or project: open when there is none yet, otherwise behind its "New" button. */
function toggleForm(kind, open) {
  document.getElementById(kind + "-form").hidden = !open;
  document.getElementById(kind + "-new").setAttribute("aria-expanded", String(open));
}

function bindFormToggle(kind) {
  document.getElementById(kind + "-new").addEventListener("click", () => {
    const form = document.getElementById(kind + "-form");
    toggleForm(kind, form.hidden);
    if (!form.hidden) form.querySelector("input").focus();
  });
}

/** Suggests the short id from the name until the person types one. */
function suggestSlug(nameId, slugId) {
  const slug = document.getElementById(slugId);
  slug.addEventListener("input", () => { slug.dataset.typed = slug.value ? "1" : ""; });
  slug.form.addEventListener("reset", () => { slug.dataset.typed = ""; });
  document.getElementById(nameId).addEventListener("input", event => {
    if (slug.dataset.typed) return;
    slug.value = event.target.value.normalize("NFKD").replace(/\p{M}/gu, "").toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-+/, "").slice(0, 40).replace(/-+$/, "");
  });
}

function renderOrganizations(organizations) {
  const list = document.getElementById("org-list");
  document.getElementById("org-new").hidden = organizations.length === 0;
  toggleForm("org", organizations.length === 0);
  if (organizations.length === 0) {
    const empty = document.createElement("li");
    empty.className = "muted";
    empty.textContent = "Start here: create an organization below, then a project inside it. If someone invited you, their invitation appears at the top of this page.";
    list.replaceChildren(empty);
    return;
  }
  list.replaceChildren(...organizations.map(org => {
    const item = document.createElement("li");
    const avatar = document.createElement("span");
    avatar.className = "avatar";
    avatar.setAttribute("aria-hidden", "true");
    avatar.textContent = (org.name || org.slug || "?").trim().charAt(0);
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = org.name;
    const slug = document.createElement("span");
    slug.className = "slug";
    slug.textContent = org.slug;
    name.append(title, slug);
    const role = document.createElement("span");
    role.className = "role";
    role.textContent = plain(org.role);
    item.append(avatar, name, role);
    if (ROLE_RANK[org.role] >= ROLE_RANK.ADMIN) {
      const rename = button("Rename", () => openRename("organization", org, "/api/v1/organizations/" + org.id), true);
      rename.className = "btn btn-secondary";
      rename.setAttribute("aria-label", "Rename organization " + org.name);
      item.append(rename);
    }
    return item;
  }));
}

/* ---------- Projects & resources ---------- */

const ROLE_RANK = { VIEWER: 0, MEMBER: 1, ADMIN: 2, OWNER: 3 };
const workspace = { organizations: [], orgId: null, projectId: null, types: null, providers: null, pollTimer: null, me: null, members: {}, typeFilter: null, setupHint: null };
const IN_FLIGHT = ["REQUESTED", "PROVISIONING", "DELETING"];
const QUOTA_LABELS = {
  "compute.vm.count": ["VMs", ""], "compute.vcpus": ["vCPUs", ""], "compute.memory-gb": ["Memory", " GiB"],
  "storage.bucket.count": ["Buckets", ""], "resources.total": ["Resources", ""]
};

async function problemText(response) {
  const problem = await response.json().catch(() => ({}));
  return problem.detail || problem.title || ("Request failed (" + response.status + ")");
}

function option(value, label) {
  const o = document.createElement("option");
  o.value = value;
  o.textContent = label;
  return o;
}

function canAdmin() {
  const org = workspace.organizations.find(o => o.id === workspace.orgId);
  return !!org && ROLE_RANK[org.role] >= ROLE_RANK.ADMIN;
}

function memberLabel(userId) {
  if (workspace.me && userId === workspace.me.id) return "you";
  return workspace.members[userId] || "a member";
}

function canWrite() {
  const org = workspace.organizations.find(o => o.id === workspace.orgId);
  return !!org && ROLE_RANK[org.role] >= ROLE_RANK.MEMBER;
}

function projectsPath() {
  return "/api/v1/organizations/" + workspace.orgId + "/projects";
}

function resourcesPath() {
  return projectsPath() + "/" + workspace.projectId + "/resources";
}

async function renderWorkspace(organizations) {
  workspace.organizations = organizations;
  const section = document.getElementById("workspace-section");
  section.hidden = organizations.length === 0;
  document.getElementById("context-section").hidden = organizations.length === 0;
  if (organizations.length === 0) {
    resetServiceAccounts();
    return;
  }
  const select = document.getElementById("ws-org");
  if (!organizations.some(o => o.id === workspace.orgId)) workspace.orgId = organizations[0].id;
  select.replaceChildren(...organizations.map(o => option(o.id, o.name + " (" + plain(o.role) + ")")));
  select.value = workspace.orgId;
  await Promise.all([loadProjects(), loadServiceAccounts()]);
}

async function loadProjects(selectId) {
  await loadMembers();
  const select = document.getElementById("ws-project");
  const response = await apiFetch(projectsPath());
  if (!response.ok) {
    select.replaceChildren(option("", "Projects could not be loaded"));
    select.disabled = true;
    return;
  }
  const projects = await response.json();
  workspace.projects = projects;
  document.getElementById("project-rename").hidden = projects.length === 0 || !canWrite();
  document.getElementById("project-new").hidden = projects.length === 0 || !canWrite();
  toggleForm("project", projects.length === 0 && canWrite());
  select.disabled = projects.length === 0;
  if (projects.length === 0) {
    select.replaceChildren(option("", canWrite() ? "No projects yet: create one below" : "No projects yet"));
    workspace.projectId = null;
  } else {
    select.replaceChildren(...projects.map(p => option(p.id, p.name + " · " + p.slug)));
    const keep = selectId || workspace.projectId;
    workspace.projectId = projects.some(p => p.id === keep) ? keep : projects[0].id;
    select.value = workspace.projectId;
  }
  await loadResources();
}

/** The settings of a resource in plain words; an unknown kind falls back to the setting names. */
function specSummary(type, spec) {
  const v = spec || {};
  switch (type) {
    case "compute.vm": return [v.vcpus + " vCPU" + (v.vcpus === 1 ? "" : "s"), v.memoryGb + " GiB memory", v.diskGb + " GiB disk", v.image].join(" · ");
    case "storage.bucket": return bucketAccess(v.readRole, v.writeRole);
    case "network.vpc": return "addresses " + v.cidr;
    case "network.subnet": return "addresses " + v.cidr + " in " + v.network;
    case "network.firewall-rule": return [v.action, v.direction === "egress" ? "outgoing" : "incoming",
      v.protocol === "all" ? "traffic" : v.protocol + (v.protocol === "icmp" ? "" : v.portFrom === v.portTo ? " port " + v.portFrom : " ports " + v.portFrom + "–" + v.portTo),
      v.direction === "egress" ? "to" : "from", v.source === "0.0.0.0/0" ? "anywhere" : v.source, "on", v.network].join(" ");
    case "network.public-ip": return "on " + v.network;
    default: return Object.entries(v).map(([k, value]) => k + " " + value).join(" · ");
  }
}

function roleAndUp(role) {
  return role === "OWNER" ? "owners" : plain(role).toLowerCase() + "s and up";
}

function bucketAccess(readRole, writeRole) {
  return "read: " + roleAndUp(readRole) + " · change: " + roleAndUp(writeRole);
}

function typeLabel(type) {
  const known = (workspace.types || []).find(t => t.type === type);
  return known ? known.displayName : type;
}

/** Short name of the provider that owns a resource. */
function providerLabel(resource) {
  if (resource.simulated) return "Simulated";
  const known = (workspace.providers || []).find(p => p.id === resource.provider);
  return known ? known.displayName : resource.provider === "oci" ? "Oracle Cloud" : resource.provider;
}

/** The provider that would create a type (the server lists them in the order it picks them). */
function providerForType(type) {
  return (workspace.providers || []).find(p => (p.supportedTypes || []).includes(type));
}

function inFilter(type) {
  return !workspace.typeFilter || workspace.typeFilter.includes(type);
}

/** The state people see: a create that waits for a free machine at the provider is not simply "Provisioning". */
function shownState(resource) {
  return resource.activeOperation && resource.activeOperation.waitingForCapacity ? "WAITING_FOR_CAPACITY" : resource.state;
}

/** When the next try for a free machine is, and until when ASAA Cloud keeps trying. */
function capacityWaitText(op) {
  const clock = value => new Date(value).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
  const due = op.state === "RUNNING" || new Date(op.nextAttemptAt) <= new Date();
  return (due ? "trying again now" : "next try at about " + clock(op.nextAttemptAt)) + ", keeps trying until "
    + DATE_TIME.format(new Date(op.deadlineAt)) + (op.lastError ? ". " + op.lastError : "");
}

/** Nothing changes for minutes while every running operation only waits for a free machine. */
function refreshDelay(operations) {
  return operations.length > 0 && operations.every(op => op.waitingForCapacity && op.state === "PENDING") ? 20000 : 1500;
}

function renderResources(allResources) {
  const list = document.getElementById("resource-list");
  const resources = allResources.filter(r => inFilter(r.type));
  document.getElementById("network-names").replaceChildren(...allResources
    .filter(r => r.type === "network.vpc" && r.state === "ACTIVE").map(r => option(r.name, r.name)));
  const offered = (workspace.types || []).filter(t => inFilter(t.type));
  document.getElementById("subnet-names").replaceChildren(...allResources
    .filter(r => r.type === "network.subnet" && r.state === "ACTIVE").map(r => option(r.name, r.name)));
  const nextSimulated = offered.some(t => (providerForType(t.type) || {}).simulated);
  document.getElementById("simulated-note").hidden = !resources.some(r => r.simulated) && !nextSimulated;
  const setup = document.getElementById("simulated-setup");
  setup.hidden = !(canAdmin() && nextSimulated && workspace.setupHint);
  setup.textContent = setup.hidden ? "" : " " + workspace.setupHint;
  if (resources.length === 0) {
    const empty = document.createElement("li");
    empty.className = "muted";
    empty.textContent = (workspace.typeFilter ? "No resources of this kind in this project yet." : "No resources in this project yet.")
      + (canWrite() ? " Create the first one below." : " A member of this organization can create one.");
    list.replaceChildren(empty);
    return;
  }
  list.replaceChildren(...resources.map(r => {
    const item = document.createElement("li");
    item.dataset.resourceId = r.id;
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = r.name;
    const meta = document.createElement("span");
    meta.className = "slug";
    const op = r.activeOperation;
    const approval = r.pendingApproval;
    let progress = approval ? " · waiting for approval: " + approval.reasons.join("; ") : "";
    if (op && op.waitingForCapacity) {
      progress = " · " + capacityWaitText(op);
    } else if (op) {
      progress = " · " + op.kind.toLowerCase() + " " + op.state.toLowerCase()
        + (op.attempts > 0 ? " (attempt " + op.attempts + " of " + op.maxAttempts + ")" : "")
        + (op.cancelRequested ? ", cancel requested" : "")
        + (op.lastError ? ": " + op.lastError : "");
    }
    meta.textContent = typeLabel(r.type) + " · " + specSummary(r.type, r.spec)
      + (r.powerState ? " · " + r.powerState.toLowerCase() : "") + (r.address ? " · " + r.address : "") + progress
      + (r.failureReason ? " · " + r.failureReason : "");
    name.append(title, meta);
    const state = document.createElement("span");
    state.className = "state state-" + shownState(r);
    state.textContent = plain(shownState(r));
    item.append(name);
    if (r.simulated || r.type !== "storage.bucket") {
      const provider = document.createElement("span");
      provider.className = r.simulated ? "sim" : "provider-tag";
      provider.textContent = providerLabel(r);
      provider.title = r.simulated ? "Created by the local simulator: no real infrastructure exists" : "Really exists at this provider";
      item.append(provider);
    }
    item.append(state);
    if (approval && (canAdmin() || (workspace.me && approval.requestedBy === workspace.me.id))) {
      const withdraw = button("Withdraw", () => decideApproval(approval, "withdraw"), true);
      withdraw.setAttribute("aria-label", "Withdraw the approval request for " + r.name);
      item.append(withdraw);
    } else if (canWrite() && op && op.kind === "CREATE" && !op.cancelRequested) {
      const cancel = button("Cancel", () => cancelOperation(op), true);
      cancel.setAttribute("aria-label", "Cancel creating " + r.name);
      if (op.waitingForCapacity) {
        const choices = document.createElement("span");
        choices.className = "actions";
        choices.append(routeLink("Details", "#/compute/instance/" + r.id, "Details of " + r.name), cancel, deleteButton(r));
        item.append(choices);
      } else {
        item.append(cancel);
      }
    } else {
      const actions = document.createElement("span");
      actions.className = "actions";
      if (r.type === "compute.vm" && r.state !== "DELETED") {
        actions.append(routeLink("Details", "#/compute/instance/" + r.id, "Details of " + r.name));
      }
      if (r.type === "storage.bucket" && r.state === "ACTIVE" && !r.simulated) {
        actions.append(routeLink("Open", "#/storage/bucket/" + r.id, "Open bucket " + r.name));
      }
      if (canWrite() && !op && r.type === "compute.vm" && r.state === "ACTIVE") {
        powerActions(r).forEach(b => actions.append(b));
      }
      if (canWrite() && !op && (r.state === "ACTIVE" || r.state === "FAILED")) {
        actions.append(deleteButton(r));
      }
      if (actions.childElementCount > 0) item.append(actions);
    }
    return item;
  }));
}

function deleteButton(resource) {
  const remove = button("Delete", () => deleteResource(resource), true);
  remove.setAttribute("aria-label", "Delete " + resource.name);
  remove.classList.add("danger");
  return remove;
}

function routeLink(label, href, ariaLabel) {
  const a = document.createElement("a");
  a.className = "link-btn";
  a.href = href;
  a.textContent = label;
  if (ariaLabel) a.setAttribute("aria-label", ariaLabel);
  return a;
}

/** Start for a stopped instance; stop and restart for a running one. Stop and restart ask first. */
function powerActions(resource, after) {
  const done = after || loadResources;
  const make = (label, action, ask) => {
    const b = button(label, async () => {
      if (ask && !window.confirm(ask)) return;
      const response = await apiFetch(resourcesPath() + "/" + resource.id + "/actions/" + action, { method: "POST" });
      if (!response.ok) {
        const box = document.getElementById(after ? "instance-error" : "resource-form-error");
        box.textContent = await problemText(response);
      }
      if (response.ok) notify(label + " requested for " + resource.name + (resource.simulated ? " (simulated)." : "."));
      await done();
    }, true);
    b.classList.add("neutral");
    b.setAttribute("aria-label", label + " " + resource.name);
    return b;
  };
  if (resource.powerState === "STOPPED") return [make("Start", "start", null)];
  return [
    make("Stop", "stop", "Stop " + resource.name + "?" + (resource.simulated ? " (simulated: only the recorded state changes)" : "")),
    make("Restart", "restart", "Restart " + resource.name + "?" + (resource.simulated ? " (simulated: only the recorded state changes)" : ""))
  ];
}

function renderPolicy(view) {
  const line = document.getElementById("policy-line");
  line.hidden = !view || !view.policy || view.isDefault;
  if (!line.hidden) line.textContent = "Organization policy: " + policySentence(view.policy);
}

/** A policy's restrictions in one line. */
function policySentence(p) {
  const parts = [];
  if (p.allowedTypes) parts.push("only " + p.allowedTypes.map(typeLabel).join(", "));
  if (p.allowedImages) parts.push("systems: " + p.allowedImages.join(", "));
  if (p.maxVcpusPerVm) parts.push("max " + p.maxVcpusPerVm + " vCPUs per machine");
  if (p.maxMemoryGbPerVm) parts.push("max " + p.maxMemoryGbPerVm + " GiB per machine");
  const a = p.approval;
  if (a && a.always) parts.push("everything new needs an approval");
  else if (a) {
    const rules = [];
    if (a.types && a.types.length) rules.push(a.types.map(typeLabel).join(", "));
    if (a.vcpusAbove != null) rules.push("more than " + a.vcpusAbove + " vCPUs");
    if (a.memoryGbAbove != null) rules.push("more than " + a.memoryGbAbove + " GiB");
    if (rules.length) parts.push("approval needed for " + rules.join(" or "));
  }
  return parts.length ? parts.join(" · ") : "no restrictions";
}

function renderApprovals(requests) {
  const area = document.getElementById("approval-area");
  const pending = requests.filter(a => a.projectId === workspace.projectId && inFilter(a.resourceType));
  area.hidden = pending.length === 0;
  document.getElementById("approval-list").replaceChildren(...pending.map(a => {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = (a.resourceName || "resource") + " · requested by " + memberLabel(a.requestedBy);
    const meta = document.createElement("span");
    meta.className = "slug";
    fillMeta(meta, [typeLabel(a.resourceType), specSummary(a.resourceType, a.spec), a.reasons.join("; "), ["expires ", timeNode(a.expiresAt)]]);
    name.append(title, meta);
    item.append(name);
    const mine = workspace.me && a.requestedBy === workspace.me.id;
    if (canAdmin() && !mine) {
      const actions = document.createElement("span");
      actions.className = "actions";
      const approve = button("Approve", () => decideApproval(a, "approve"), true);
      approve.classList.add("approve");
      approve.setAttribute("aria-label", "Approve " + (a.resourceName || "request"));
      const reject = button("Reject", () => decideApproval(a, "reject"), true);
      reject.setAttribute("aria-label", "Reject " + (a.resourceName || "request"));
      reject.classList.add("danger");
      actions.append(approve, reject);
      item.append(actions);
    } else if (mine) {
      const note = document.createElement("span");
      note.className = "state";
      note.textContent = "Another admin must decide";
      item.append(note);
    }
    return item;
  }));
}

async function decideApproval(approval, action) {
  let body;
  if (action === "reject") {
    const reason = window.prompt("Why is this request rejected? The requester will see this reason.");
    if (!reason || !reason.trim()) return;
    body = JSON.stringify({ comment: reason.trim() });
  } else if (action === "withdraw" && !window.confirm("Withdraw this approval request?")) {
    return;
  }
  const response = await apiFetch("/api/v1/organizations/" + workspace.orgId + "/approvals/" + approval.id + "/" + action, {
    method: "POST",
    headers: body ? { "Content-Type": "application/json" } : {},
    body
  });
  if (!response.ok) {
    document.getElementById("resource-form-error").textContent = await problemText(response);
  } else {
    notify("Request " + { approve: "approved", reject: "rejected", withdraw: "withdrawn" }[action] + ".");
  }
  await loadResources();
}

async function loadMembers() {
  const response = await apiFetch("/api/v1/organizations/" + workspace.orgId + "/members");
  workspace.members = {};
  if (response.ok) (await response.json()).forEach(m => { workspace.members[m.userId] = m.email || m.displayName; });
}

/** The limits that matter on the current page; the overview and Settings show all of them. */
function quotasForPage(usage) {
  const types = workspace.typeFilter;
  if (!types) return usage;
  const own = types.includes("compute.vm") ? "compute." : types.includes("storage.bucket") ? "storage." : null;
  return usage.filter(u => u.metric === "resources.total" || (own && u.metric.startsWith(own)));
}

function renderQuotas(allUsage) {
  const usage = quotasForPage(allUsage);
  const line = document.getElementById("quota-line");
  line.hidden = usage.length === 0;
  line.replaceChildren(document.createTextNode("Used of your organization's limits: "));
  usage.forEach((u, i) => {
    const [label, unit] = QUOTA_LABELS[u.metric] || [u.metric, ""];
    const part = document.createElement("span");
    part.textContent = label + " " + u.used + "/" + u.limit + unit;
    if (u.remaining === 0) part.className = "full";
    part.title = u.description;
    if (i > 0) line.append(document.createTextNode(" · "));
    line.append(part);
  });
}

/** The form names the one kind a page creates; the overview and networking offer several. */
function nameResourceForm() {
  const offered = (workspace.types || []).filter(t => inFilter(t.type));
  document.getElementById("resource-type-field").hidden = offered.length === 1;
  const single = offered.length === 1 ? offered[0].type : null;
  document.getElementById("resource-name").placeholder = single === "storage.bucket" ? "shared-files" : single ? "web-1" : "my-resource";
  setText("resource-form-title", "New " + (offered.length === 1 ? offered[0].displayName.toLowerCase() : "resource"));
}

async function loadResources() {
  clearTimeout(workspace.pollTimer);
  const area = document.getElementById("resource-area");
  area.hidden = !workspace.projectId;
  if (!workspace.projectId) return;
  const projectAtStart = workspace.projectId;
  await loadCatalogue();
  document.getElementById("resource-form").hidden = !canWrite() || (workspace.types || []).filter(t => inFilter(t.type)).length === 0;
  const response = await apiFetch(resourcesPath());
  if (!response.ok) {
    const failed = document.createElement("li");
    failed.className = "muted";
    failed.textContent = await problemText(response);
    document.getElementById("resource-list").replaceChildren(failed);
    return;
  }
  const resources = await response.json();
  if (workspace.projectId !== projectAtStart) return; // the user switched project meanwhile
  renderResources(resources);
  const orgPath = "/api/v1/organizations/" + workspace.orgId;
  const [quotas, policy, approvals] = await Promise.all([
    apiFetch(orgPath + "/quotas"), apiFetch(orgPath + "/policy"), apiFetch(orgPath + "/approvals?state=PENDING")]);
  if (quotas.ok) renderQuotas(await quotas.json());
  if (policy.ok) renderPolicy(await policy.json());
  if (approvals.ok) renderApprovals(await approvals.json());
  // Create and delete run in the background: refresh until nothing is in flight.
  const inFlight = resources.some(r => IN_FLIGHT.includes(r.state) || r.activeOperation);
  if (inFlight) {
    workspace.pollTimer = setTimeout(loadResources, refreshDelay(resources.map(r => r.activeOperation).filter(Boolean)));
  } else if (workspace.hadInFlight && currentRoute && currentRoute.key === "storage") {
    loadStorage(); // a bucket was just created or deleted: refresh the bucket list too
  }
  workspace.hadInFlight = inFlight;
}

async function cancelOperation(op) {
  const response = await apiFetch("/api/v1/organizations/" + workspace.orgId + "/operations/" + op.id + "/cancel", { method: "POST" });
  if (!response.ok) {
    document.getElementById("resource-form-error").textContent = await problemText(response);
  }
  await loadResources();
}

async function loadCatalogue() {
  // Which provider serves a type, and with which settings, can differ between organizations.
  if (workspace.types && workspace.catalogueOrg === workspace.orgId) return;
  const orgId = workspace.orgId;
  const base = "/api/v1/organizations/" + orgId;
  const [types, providers] = await Promise.all([apiFetch(base + "/resource-types"), apiFetch(base + "/providers")]);
  if (workspace.orgId !== orgId) return; // the user switched organization meanwhile
  workspace.catalogueOrg = orgId;
  workspace.types = types.ok ? await types.json() : [];
  workspace.providers = providers.ok ? await providers.json() : [];
  renderTypeOptions();
}

const FIELD_LABELS = { readRole: "Who may see and download files", writeRole: "Who may upload and delete files",
  source: "From or to which addresses (0.0.0.0/0 means anywhere)", network: "Virtual network", subnet: "Subnet",
  sshPublicKey: "Your SSH public key (one line; never the private key)", publicAddress: "Reachable from the internet (firewall rules still apply)" };

function choiceLabel(field, value) {
  if (field.name === "readRole" || field.name === "writeRole") return value === "OWNER" ? "Owners only" : plain(value) + "s and up";
  return { ingress: "Incoming", egress: "Outgoing", allow: "Allow", deny: "Deny", all: "All" }[value] || value;
}

/** The create form offers only the types of the current page (all of them on the overview). */
function renderTypeOptions() {
  const select = document.getElementById("resource-type");
  const offered = (workspace.types || []).filter(t => inFilter(t.type));
  select.replaceChildren(...offered.map(t => {
    const provider = providerForType(t.type);
    return option(t.type, t.displayName + (provider && provider.simulated ? " (simulated)" : ""));
  }));
  nameResourceForm();
  renderTypeFields();
}

function renderTypeFields() {
  const container = document.getElementById("resource-fields");
  const type = (workspace.types || []).find(t => t.type === document.getElementById("resource-type").value);
  if (!type) {
    container.replaceChildren();
    return;
  }
  const inputs = type.fields.map(f => {
    const wrap = document.createElement("div");
    wrap.className = "field";
    const id = "spec-" + f.name;
    const label = document.createElement("label");
    label.htmlFor = id;
    label.textContent = FIELD_LABELS[f.name] || f.description;
    let input;
    if (f.kind === "CHOICE") {
      input = document.createElement("select");
      if (f.defaultValue == null) input.append(option("", "Choose…"));
      f.choices.forEach(c => input.append(option(c, choiceLabel(f, c))));
      if (f.defaultValue != null) input.value = f.defaultValue;
    } else if (f.kind === "BOOLEAN") {
      wrap.className = "field check";
      input = document.createElement("input");
      input.type = "checkbox";
      input.checked = !!f.defaultValue;
    } else if (f.kind === "TEXT") {
      input = document.createElement("input");
      input.type = "text";
      input.maxLength = f.maxLength || 100;
      input.autocomplete = "off";
      input.spellcheck = false;
      if (f.pattern) input.pattern = f.pattern.replace(/^\^/, "").replace(/\$$/, "");
      if (f.name === "network") input.setAttribute("list", "network-names");
      if (f.name === "subnet") input.setAttribute("list", "subnet-names");
      if (f.defaultValue != null) input.value = f.defaultValue;
    } else {
      input = document.createElement("input");
      input.type = "number";
      input.min = f.min;
      input.max = f.max;
      input.step = 1;
      input.inputMode = "numeric";
      if (f.defaultValue != null) input.value = f.defaultValue;
    }
    input.id = id;
    input.name = "spec." + f.name;
    input.dataset.kind = f.kind;
    if (f.defaultValue == null && !f.optional) input.required = true;
    if (f.optional) input.dataset.optional = "true";
    if (f.kind === "BOOLEAN") wrap.append(input, label); else wrap.append(label, input);
    return wrap;
  });
  // Settings that can be left out stay folded away.
  const optional = inputs.filter((_, i) => type.fields[i].optional);
  container.replaceChildren(...inputs.filter((_, i) => !type.fields[i].optional));
  if (optional.length > 0) {
    const more = document.createElement("details");
    more.className = "more-fields";
    const summary = document.createElement("summary");
    summary.textContent = "More options";
    more.append(summary, ...optional);
    container.append(more);
  }
}

function readSpec(form) {
  const spec = {};
  form.querySelectorAll("[name^='spec.']").forEach(input => {
    const key = input.name.slice(5);
    if (input.dataset.kind === "BOOLEAN") { if (input.checked || !input.dataset.optional) spec[key] = input.checked; }
    else if (input.value === "") return;
    else if (input.dataset.kind === "INTEGER") spec[key] = Number(input.value);
    else spec[key] = input.value;
  });
  return spec;
}

async function createResource(event) {
  event.preventDefault();
  const form = event.target;
  const errorBox = document.getElementById("resource-form-error");
  errorBox.textContent = "";
  const body = JSON.stringify({
    type: form.elements.namedItem("resourceType").value,
    name: form.elements.namedItem("resourceName").value.trim(),
    spec: readSpec(form)
  });
  // One key per distinct request: retrying the same request (e.g. after a network error) cannot create a duplicate.
  if (form.dataset.body !== body) {
    form.dataset.body = body;
    form.dataset.key = crypto.randomUUID();
  }
  const submit = form.querySelector("button[type=submit]");
  submit.disabled = true;
  try {
    const response = await apiFetch(resourcesPath(), {
      method: "POST",
      headers: { "Content-Type": "application/json", "Idempotency-Key": form.dataset.key },
      body
    });
    if (!response.ok) {
      errorBox.textContent = await problemText(response);
      return;
    }
    delete form.dataset.body;
    delete form.dataset.key;
    const created = await response.json();
    notify(created.state === "AWAITING_APPROVAL" ? created.name + " waits for an admin's approval." : created.name + " is being created" + (created.simulated ? " (simulated)." : "."));
    form.elements.namedItem("resourceName").value = "";
    await loadResources();
  } catch (error) {
    errorBox.textContent = "Network error: press Create resource again to retry safely.";
  } finally {
    submit.disabled = false;
  }
}

async function deleteResource(resource) {
  if (!window.confirm("Delete " + resource.name + "? This cannot be undone.")) return;
  const response = await apiFetch(resourcesPath() + "/" + resource.id, { method: "DELETE" });
  if (!response.ok) {
    document.getElementById("resource-form-error").textContent = await problemText(response);
  } else {
    notify(resource.name + " is being deleted.");
  }
  await loadResources();
}

async function createProject(event) {
  event.preventDefault();
  const form = event.target;
  const errorBox = document.getElementById("project-form-error");
  errorBox.textContent = "";
  const submit = form.querySelector("button");
  submit.disabled = true;
  try {
    const response = await apiFetch(projectsPath(), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        slug: form.elements.namedItem("projectSlug").value.trim(),
        name: form.elements.namedItem("projectName").value.trim()
      })
    });
    if (!response.ok) {
      errorBox.textContent = await problemText(response);
      return;
    }
    const project = await response.json();
    form.reset();
    notify("Project " + project.name + " created.");
    await loadProjects(project.id);
  } finally {
    submit.disabled = false;
  }
}

const rename = { path: null };

function openRename(kind, current, path) {
  rename.path = path;
  setText("rename-title", "Rename " + kind + " " + current.name);
  document.getElementById("rename-slug").value = current.slug;
  document.getElementById("rename-name").value = current.name;
  setText("rename-error", "");
  document.getElementById("rename-dialog").showModal();
}

async function submitRename(event) {
  event.preventDefault();
  const form = event.target;
  const submit = form.querySelector("button[type=submit]");
  submit.disabled = true;
  try {
    const response = await apiFetch(rename.path, {
      method: "PUT", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ slug: form.elements.namedItem("renameSlug").value.trim(), name: form.elements.namedItem("renameName").value.trim() })
    });
    if (!response.ok) {
      setText("rename-error", await problemText(response));
      return;
    }
    document.getElementById("rename-dialog").close();
    notify("Renamed.");
    await loadSignedInView();
  } catch (error) {
    // The page's own message would be hidden behind the dialog.
    setText("rename-error", "The server could not be reached. Check your connection and try again.");
  } finally {
    submit.disabled = false;
  }
}

/* ---------- Invitations addressed to the signed-in person ---------- */

async function loadMyInvitations() {
  const response = await apiFetch("/api/v1/me/invitations");
  const invitations = response.ok ? await response.json() : [];
  if (!signedIn()) return;
  document.getElementById("my-invitations").hidden = invitations.length === 0;
  document.getElementById("my-invitation-list").replaceChildren(...invitations.map(i => {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = i.organizationName;
    const meta = document.createElement("span");
    meta.className = "slug";
    fillMeta(meta, [i.organizationSlug, "as " + plain(i.role).toLowerCase(), i.invitedBy ? "invited by " + i.invitedBy : null, ["expires ", timeNode(i.expiresAt)]]);
    name.append(title, meta);
    const actions = document.createElement("span");
    actions.className = "actions";
    const accept = button("Accept", () => answerInvitation(i, "accept"), true);
    accept.classList.add("approve");
    accept.setAttribute("aria-label", "Accept the invitation to " + i.organizationName);
    const decline = button("Decline", () => answerInvitation(i, "decline"), true);
    decline.setAttribute("aria-label", "Decline the invitation to " + i.organizationName);
    actions.append(accept, decline);
    item.append(name, actions);
    return item;
  }));
}

async function answerInvitation(invitation, action) {
  if (action === "decline" && !window.confirm("Decline the invitation to " + invitation.organizationName + "?")) return;
  const response = await apiFetch("/api/v1/me/invitations/" + invitation.id + "/" + action, { method: "POST" });
  setText("my-invitation-error", response.ok ? "" : await problemText(response));
  if (response.ok) notify(action === "accept" ? "You joined " + invitation.organizationName + "." : "Invitation declined.");
  if (response.ok && action === "accept") {
    workspace.orgId = (await response.json()).id;
    workspace.projectId = null;
    await loadSignedInView();
  } else {
    await loadMyInvitations();
  }
}

function bindWorkspace() {
  bindFormToggle("org");
  bindFormToggle("project");
  suggestSlug("org-name", "org-slug");
  suggestSlug("project-name", "project-slug");
  document.getElementById("rename-form").addEventListener("submit", submitRename);
  document.getElementById("rename-cancel").addEventListener("click", () => document.getElementById("rename-dialog").close());
  document.getElementById("project-rename").addEventListener("click", () => {
    const project = (workspace.projects || []).find(p => p.id === workspace.projectId);
    if (project) openRename("project", project, projectsPath() + "/" + project.id);
  });
  document.getElementById("ws-org").addEventListener("change", async event => {
    workspace.orgId = event.target.value;
    workspace.projectId = null;
    await Promise.all([loadProjects(), loadServiceAccounts()]);
    loadPage(parseRoute());
  });
  document.getElementById("ws-project").addEventListener("change", async event => {
    workspace.projectId = event.target.value;
    await loadResources();
    loadPage(parseRoute());
  });
  document.getElementById("project-form").addEventListener("submit", createProject);
  document.getElementById("resource-form").addEventListener("submit", createResource);
  document.getElementById("resource-type").addEventListener("change", renderTypeFields);
  bindServiceAccounts();
}

/* ---------- Service accounts & API keys (IAM-10) ---------- */
// Admins and owners manage the organization's service accounts and their API keys. A new key's secret is
// shown once, kept only in the page (never in storage), and removed from the page when dismissed.

const serviceAccounts = { orgId: null, accountId: null, accounts: [] };

function serviceAccountsPath() {
  return "/api/v1/organizations/" + workspace.orgId + "/service-accounts";
}

function emptyNote(text) {
  const note = document.createElement("p");
  note.className = "empty-note";
  note.textContent = text;
  return note;
}

function mutedItem(text) {
  const item = document.createElement("li");
  item.className = "muted";
  item.textContent = text;
  return item;
}


function stateChip(state) {
  const chip = document.createElement("span");
  chip.className = "state state-" + state;
  chip.textContent = plain(state);
  return chip;
}

function hideSecret() {
  document.getElementById("sa-secret").hidden = true;
  document.getElementById("sa-secret-value").textContent = "";
}

function showSecret(secret) {
  document.getElementById("sa-secret-value").textContent = secret;
  const box = document.getElementById("sa-secret");
  box.hidden = false;
  document.getElementById("sa-secret-copy").textContent = "Copy";
  box.scrollIntoView({ block: "nearest" });
  document.getElementById("sa-secret-copy").focus();
}

function resetServiceAccounts() {
  hideSecret();
  serviceAccounts.orgId = null;
  serviceAccounts.accountId = null;
  serviceAccounts.accounts = [];
  document.getElementById("sa-section").hidden = true;
}

async function loadServiceAccounts() {
  const section = document.getElementById("sa-section");
  const orgAtStart = workspace.orgId;
  if (!canAdmin()) {
    resetServiceAccounts();
    return;
  }
  if (serviceAccounts.orgId !== orgAtStart) {
    hideSecret();
    serviceAccounts.accountId = null;
    serviceAccounts.orgId = orgAtStart;
  }
  const org = workspace.organizations.find(o => o.id === orgAtStart);
  setText("sa-org-name", org.name);
  section.hidden = false;
  const response = await apiFetch(serviceAccountsPath());
  if (workspace.orgId !== orgAtStart) return; // the user switched organization meanwhile
  if (!response.ok) {
    document.getElementById("sa-list").replaceChildren(mutedItem(await problemText(response)));
    document.getElementById("sa-keys").hidden = true;
    return;
  }
  serviceAccounts.accounts = await response.json();
  if (!serviceAccounts.accounts.some(a => a.id === serviceAccounts.accountId)) serviceAccounts.accountId = null;
  renderServiceAccounts();
  await loadApiKeys();
}

function renderServiceAccounts() {
  const list = document.getElementById("sa-list");
  if (serviceAccounts.accounts.length === 0) {
    list.replaceChildren(mutedItem("No service accounts yet. Create one below to use the CLI or an SDK."));
    return;
  }
  list.replaceChildren(...serviceAccounts.accounts.map(a => {
    const item = document.createElement("li");
    item.dataset.serviceAccountId = a.id;
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = a.name;
    const meta = document.createElement("span");
    meta.className = "slug";
    fillMeta(meta, [a.role ? plain(a.role) : "no role", a.description, ["created ", timeNode(a.createdAt)],
      a.disabledAt ? ["disabled ", timeNode(a.disabledAt)] : null]);
    name.append(title, meta);
    item.append(name, stateChip(a.state));
    const actions = document.createElement("span");
    actions.className = "actions";
    const keys = button("Keys", () => selectServiceAccount(a.id), true);
    keys.classList.add("neutral");
    keys.setAttribute("aria-label", "API keys of " + a.name);
    keys.setAttribute("aria-pressed", String(a.id === serviceAccounts.accountId));
    actions.append(keys);
    if (a.state === "ACTIVE") {
      const disable = button("Disable", () => disableServiceAccount(a), true);
      disable.setAttribute("aria-label", "Disable " + a.name);
      disable.classList.add("danger");
      actions.append(disable);
    }
    item.append(actions);
    return item;
  }));
}

async function selectServiceAccount(accountId) {
  serviceAccounts.accountId = serviceAccounts.accountId === accountId ? null : accountId;
  document.getElementById("sa-key-form-error").textContent = "";
  renderServiceAccounts();
  await loadApiKeys();
}

async function loadApiKeys() {
  const area = document.getElementById("sa-keys");
  const account = serviceAccounts.accounts.find(a => a.id === serviceAccounts.accountId);
  area.hidden = !account;
  if (!account) return;
  setText("sa-keys-title", "API keys of " + account.name);
  document.getElementById("sa-key-form").hidden = account.state !== "ACTIVE";
  const list = document.getElementById("sa-key-list");
  const response = await apiFetch(serviceAccountsPath() + "/" + account.id + "/keys");
  if (serviceAccounts.accountId !== account.id) return;
  if (!response.ok) {
    list.replaceChildren(mutedItem(await problemText(response)));
    return;
  }
  const keys = await response.json();
  if (keys.length === 0) {
    list.replaceChildren(mutedItem(account.state === "ACTIVE" ? "No API keys yet." : "This account is disabled."));
    return;
  }
  list.replaceChildren(...keys.map(k => {
    const item = document.createElement("li");
    item.dataset.keyId = k.id;
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = k.name;
    const meta = document.createElement("span");
    meta.className = "slug";
    fillMeta(meta, [["created ", timeNode(k.createdAt)],
      [k.state === "EXPIRED" ? "expired " : "expires ", timeNode(k.expiresAt)],
      k.lastUsedAt ? ["last used ", timeNode(k.lastUsedAt)] : "never used",
      k.revokedAt ? ["revoked ", timeNode(k.revokedAt)] : null]);
    name.append(title, meta);
    item.append(name, stateChip(k.state));
    if (k.state === "ACTIVE") {
      const revoke = button("Revoke", () => revokeApiKey(account, k), true);
      revoke.setAttribute("aria-label", "Revoke key " + k.name);
      revoke.classList.add("danger");
      item.append(revoke);
    }
    return item;
  }));
}

async function createServiceAccount(event) {
  event.preventDefault();
  const form = event.target;
  const errorBox = document.getElementById("sa-form-error");
  errorBox.textContent = "";
  const submit = form.querySelector("button[type=submit]");
  submit.disabled = true;
  try {
    const description = form.elements.namedItem("saDescription").value.trim();
    const response = await apiFetch(serviceAccountsPath(), {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        name: form.elements.namedItem("saName").value.trim(),
        role: form.elements.namedItem("saRole").value,
        description: description || null
      })
    });
    if (!response.ok) {
      errorBox.textContent = await problemText(response);
      return;
    }
    const created = await response.json();
    form.reset();
    notify("Service account " + created.name + " created. Create a key for it next.");
    serviceAccounts.accountId = created.id;
    await loadServiceAccounts();
  } finally {
    submit.disabled = false;
  }
}

async function disableServiceAccount(account) {
  if (!window.confirm("Disable " + account.name + "? Its API keys stop working at once and it cannot be enabled again.")) return;
  const response = await apiFetch(serviceAccountsPath() + "/" + account.id, { method: "DELETE" });
  if (!response.ok) {
    document.getElementById("sa-form-error").textContent = await problemText(response);
  } else {
    notify(account.name + " disabled.");
  }
  await loadServiceAccounts();
}

async function createApiKey(event) {
  event.preventDefault();
  const form = event.target;
  const errorBox = document.getElementById("sa-key-form-error");
  errorBox.textContent = "";
  const accountId = serviceAccounts.accountId;
  if (!accountId) return;
  const days = Number(form.elements.namedItem("expiresInDays").value);
  if (!Number.isInteger(days) || days < 1 || days > 365) {
    errorBox.textContent = "Expiry must be a whole number of days from 1 to 365.";
    return;
  }
  const submit = form.querySelector("button[type=submit]");
  submit.disabled = true;
  try {
    const response = await apiFetch(serviceAccountsPath() + "/" + accountId + "/keys", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ name: form.elements.namedItem("keyName").value.trim(), expiresInDays: days })
    });
    if (!response.ok) {
      errorBox.textContent = await problemText(response);
      return;
    }
    const created = await response.json();
    form.reset();
    showSecret(created.secret);
    await loadApiKeys();
  } finally {
    submit.disabled = false;
  }
}

async function revokeApiKey(account, key) {
  if (!window.confirm("Revoke key " + key.name + " of " + account.name + "? Requests using it fail from now on.")) return;
  const response = await apiFetch(serviceAccountsPath() + "/" + account.id + "/keys/" + key.id, { method: "DELETE" });
  if (!response.ok) {
    document.getElementById("sa-key-form-error").textContent = await problemText(response);
  } else {
    notify("Key " + key.name + " revoked.");
  }
  await loadApiKeys();
}

async function copyFrom(source, copyButton) {
  try {
    await navigator.clipboard.writeText(source.textContent);
    copyButton.textContent = "Copied";
  } catch (error) {
    // Clipboard blocked: select the text so the user can copy it by hand.
    window.getSelection().selectAllChildren(source);
    copyButton.textContent = "Selected: copy it by hand";
  }
}

function copySecret() {
  return copyFrom(document.getElementById("sa-secret-value"), document.getElementById("sa-secret-copy"));
}

/** A long id or checksum behind "Details", so that touch, keyboard and screen reader users reach it too. */
function idDetails(subject, name, value) {
  const details = document.createElement("details");
  details.className = "id-details";
  const summary = document.createElement("summary");
  summary.textContent = "Details";
  summary.setAttribute("aria-label", "Details of " + subject);
  const label = document.createElement("span");
  label.textContent = name;
  const code = document.createElement("code");
  code.textContent = value;
  const copy = button("Copy", () => copyFrom(code, copy), true);
  copy.classList.add("neutral");
  details.append(summary, label, code, copy);
  return details;
}

function bindServiceAccounts() {
  document.getElementById("sa-form").addEventListener("submit", createServiceAccount);
  document.getElementById("sa-key-form").addEventListener("submit", createApiKey);
  document.getElementById("sa-secret-copy").addEventListener("click", copySecret);
  document.getElementById("sa-secret-done").addEventListener("click", hideSecret);
}

/**
 * Some providers (Auth0) put the name and email only in the ID token, which the API never sees: hand it over once
 * per sign-in, so members, approvals and the audit log show people instead of ids. The API verifies the token.
 */
async function syncProfile(me) {
  if (!auth.idToken || auth.profileSynced) return me;
  auth.profileSynced = true;
  const claims = decodeJwtPayload(auth.idToken);
  const verified = claims.email_verified === true;
  const newEmail = claims.email && (verified !== me.emailVerified || (verified && claims.email !== me.email));
  if (!newEmail && (!claims.name || claims.name === me.displayName)) return me;
  const response = await apiFetch("/api/v1/me/profile", {
    method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ idToken: auth.idToken })
  });
  return response.ok ? response.json() : me;
}

async function loadSignedInView() {
  const response = await apiFetch("/api/v1/me");
  if (!response.ok) throw new Error("Could not load your account (" + response.status + ")");
  const me = await syncProfile(await response.json());
  workspace.me = me;
  renderAccount(me);
  renderOrganizations(me.organizations);
  document.getElementById("org-section").hidden = false;
  await Promise.all([renderWorkspace(me.organizations), loadMyInvitations()]);
  await applyRoute();
}

async function createOrganization(event) {
  event.preventDefault();
  const form = event.target;
  const errorBox = document.getElementById("org-form-error");
  errorBox.textContent = "";
  const submit = form.querySelector("button");
  submit.disabled = true;
  try {
    const response = await apiFetch("/api/v1/organizations", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ slug: form.elements.namedItem("slug").value.trim(), name: form.elements.namedItem("name").value.trim() })
    });
    if (!response.ok) {
      const problem = await response.json().catch(() => ({}));
      errorBox.textContent = problem.detail || problem.title || ("Request failed (" + response.status + ")");
      return;
    }
    const created = await response.json();
    form.reset();
    workspace.orgId = created.id; // continue in the new organization
    workspace.projectId = null;
    notify("Organization " + created.name + " created.");
    await loadSignedInView();
  } finally {
    submit.disabled = false;
  }
}

function accountNote(text, retry) {
  const note = document.createElement("span");
  note.className = "muted";
  note.textContent = text;
  const parts = [note];
  if (retry) parts.push(button("Retry", retry, true));
  document.getElementById("account").replaceChildren(...parts);
}

// The hosted API runs on a free instance that sleeps when idle and needs up to about a minute to wake.
// Until it answers, the proxy returns errors or times out: keep retrying instead of reporting
// "Sign-in not configured", which is only true when the server itself says authEnabled is false.
const CONFIG_WAIT_MS = 150000;
const CONFIG_ATTEMPT_MS = 30000;

async function fetchConsoleConfig() {
  const deadline = Date.now() + CONFIG_WAIT_MS;
  let delay = 2000;
  for (let attempt = 1; ; attempt++) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), CONFIG_ATTEMPT_MS);
    try {
      const response = await fetch("/api/v1/platform/console-config",
        { headers: { Accept: "application/json" }, cache: "no-store", signal: controller.signal });
      if (response.ok) {
        const config = await response.json();
        if (config && typeof config.authEnabled === "boolean") return config;
      }
    } catch (error) {
      // network error, timeout or non-JSON body while the server starts: retry below
    } finally {
      clearTimeout(timer);
    }
    if (Date.now() + delay > deadline) return null;
    accountNote(attempt === 1 ? "Starting server…" : "Waking server, please wait…");
    await new Promise((resolve) => setTimeout(resolve, delay));
    delay = Math.min(delay * 2, 10000);
  }
}

async function initAuth() {
  const config = await fetchConsoleConfig();
  if (!config) {
    auth.config = null;
    accountNote("Server unreachable", () => {
      accountNote("Checking sign-in…");
      initAuth();
    });
    return;
  }
  auth.config = config;
  if (!auth.config.authEnabled) {
    renderAccount(null);
    setText("signin-needed-text", "Sign-in is not configured on this server, so these pages are not available.");
    applyRoute();
    return;
  }
  document.getElementById("org-form").addEventListener("submit", createOrganization);
  bindWorkspace();
  try {
    const handled = await handleCallback();
    if (auth.accessToken) {
      await loadSignedInView();
    } else if (!handled && sessionStorage.getItem(SIGNED_IN_KEY)) {
      await startSignIn(true);
    } else {
      renderAccount(null);
      applyRoute();
    }
  } catch (error) {
    console.error(error);
    signedOutLocally("Sign-in failed. Please try again.");
  }
}

/* ---------- Navigation: one page per platform service (hash routes, so tokens stay in memory) ---------- */

const PAGES = ["overview", "iam", "compute", "storage", "network", "monitoring", "usage", "settings"];
const PAGE_TITLES = {
  overview: "Platform overview", iam: "Identity & Access", compute: "Compute", storage: "Object Storage",
  network: "Networking", monitoring: "Monitoring", usage: "Usage", settings: "Settings"
};
const NETWORK_TYPES = ["network.vpc", "network.subnet", "network.firewall-rule", "network.public-ip"];
const WORKSPACE_VIEWS = {
  overview: [null, "Projects & resources", "Everything in the selected project."],
  compute: [["compute.vm"], "Virtual machines", "Machines of the selected project."],
  network: [NETWORK_TYPES, "Networks, subnets, firewall rules and public IPs", "Create a virtual network first; subnets, rules and addresses belong to one."],
  storage: [["storage.bucket"], "Buckets", "Buckets hold files. Who may see and change them is fixed when a bucket is created."]
};

function parseRoute() {
  const parts = window.location.hash.replace(/^#\/?/, "").split("/").filter(Boolean).map(decodeURIComponent);
  const page = PAGES.includes(parts[0]) ? parts[0] : "overview";
  const sub = page === parts[0] ? (parts[1] || null) : null;
  return { page, sub, id: parts[2] || null, key: sub ? page + "/" + sub : page };
}

function routeMatches(tokens, route) {
  return tokens.split(/\s+/).some(t => t === route.key || (t.endsWith("/*") && t.slice(0, -2) === route.page));
}

function signedIn() {
  return !!auth.accessToken;
}

/** Sections loaded per page; hidden until their data arrives (and on sign-out). */
const PAGE_SECTIONS = ["storage-section", "bucket-section", "instance-section", "iam-overview", "iam-users", "iam-roles",
  "iam-policies", "iam-audit", "monitoring-section", "usage-section", "settings-section", "iam-admin-note"];

function hidePageSections() {
  PAGE_SECTIONS.forEach(id => { document.getElementById(id).hidden = true; });
}

let currentRoute = null;

async function applyRoute(refresh) {
  const route = parseRoute();
  const changed = !currentRoute || currentRoute.key !== route.key || currentRoute.id !== route.id;
  currentRoute = route;
  document.querySelectorAll("[data-pages]").forEach(el => el.classList.toggle("off-route", !routeMatches(el.dataset.pages, route)));
  document.querySelectorAll("#main-nav .nav-item").forEach(a => {
    const on = a.dataset.page === route.page;
    a.classList.toggle("active", on);
    if (on) a.setAttribute("aria-current", "page"); else a.removeAttribute("aria-current");
  });
  document.querySelectorAll("#iam-tabs a").forEach(a => {
    if (a.dataset.key === route.key) a.setAttribute("aria-current", "page"); else a.removeAttribute("aria-current");
  });
  setText("page-eyebrow", "Console / " + PAGE_TITLES[route.page]);
  setText("page-title", PAGE_TITLES[route.page]);
  document.title = PAGE_TITLES[route.page] + " · ASAA Cloud Console";
  if (document.body.classList.contains("nav-open")) setNavigation(false);
  document.getElementById("signin-needed").hidden = signedIn() || !auth.config;
  document.getElementById("signin-needed-button").hidden = !(auth.config && auth.config.authEnabled);
  const orgNeeded = signedIn() && !!workspace.me && !currentOrg() && route.key !== "iam/roles";
  document.getElementById("org-needed").hidden = !orgNeeded;
  if (orgNeeded) {
    setText("org-needed-id", workspace.me.id);
    setText("org-needed-invite", workspace.me.emailVerified ? "ask an admin of an existing one to invite " + workspace.me.email
      + " (the invitation then appears here), or to add you with your user id:"
      : "ask an admin of an existing one to add you with your user id (your sign-in provider has not verified an email address, so an invitation cannot reach you):");
  }
  if (changed && route.page !== "overview") document.getElementById("page-title").focus({ preventScroll: true });
  if (!signedIn()) return;
  await loadPage(route, refresh);
}

async function loadPage(route, refresh) {
  const view = WORKSPACE_VIEWS[route.page];
  if (view) {
    const filterChanged = workspace.typeFilter !== view[0];
    workspace.typeFilter = view[0];
    setText("ws-title", view[1]);
    setText("ws-desc", view[2]);
    if (filterChanged) renderTypeOptions();
    if (filterChanged || refresh) await loadResources();
    // The person opened another page meanwhile: that page has loaded its own sections, so leave them alone.
    if (route !== currentRoute) return;
  }
  hidePageSections();
  try {
    if (!currentOrg() && ["storage", "compute"].includes(route.page)) return;
    if (route.key === "storage") await loadStorage();
    else if (route.key === "storage/bucket" && route.id) await loadBucket(route.id);
    else if (route.key === "compute/instance" && route.id) await loadInstance(route.id);
    else if (route.page === "iam") await loadIam(route);
    else if (route.page === "monitoring") await loadMonitoring();
    else if (route.page === "usage") await loadUsage();
    else if (route.page === "settings") await loadSettings();
  } catch (error) {
    console.error(error);
  }
}

window.addEventListener("hashchange", () => {
  showAuthError("");
  applyRoute(true);
  if (signedIn()) loadMyInvitations();
});

// A request that never reached the server (fetch rejects with TypeError) must not leave a button silently dead.
window.addEventListener("unhandledrejection", event => {
  if (event.reason instanceof TypeError) showAuthError("The server could not be reached. Check your connection and try again.");
});

function currentOrg() {
  return workspace.organizations.find(o => o.id === workspace.orgId) || null;
}

function myRole() {
  const org = currentOrg();
  return org ? org.role : null;
}

function roleAtLeast(role) {
  const mine = myRole();
  return !!mine && ROLE_RANK[mine] >= ROLE_RANK[role];
}

function orgPath() {
  return "/api/v1/organizations/" + workspace.orgId;
}

function cell(text, className) {
  const td = document.createElement("td");
  td.setAttribute("role", "cell");
  td.append(text == null ? "–" : text instanceof Node ? text : String(text));
  if (className) td.className = className;
  return td;
}

/** Fills a table; each cell carries its column name, which the stacked phone layout shows instead of the header. */
function fillTable(id, rows) {
  const table = document.getElementById(id);
  const heads = [...table.querySelectorAll("thead th")].map(th => th.textContent);
  rows.forEach(tr => [...tr.cells].forEach((td, i) => { if (tr.cells.length > 1) td.dataset.label = heads[i]; }));
  table.tBodies[0].replaceChildren(...rows);
}

function row(...cells) {
  const tr = document.createElement("tr");
  tr.setAttribute("role", "row");
  tr.append(...cells);
  return tr;
}

function statTile(label, value) {
  const wrap = document.createElement("div");
  wrap.className = "stat";
  const dt = document.createElement("dt");
  dt.textContent = label;
  const dd = document.createElement("dd");
  dd.textContent = value == null ? "–" : String(value);
  wrap.append(dt, dd);
  return wrap;
}

function kv(label, value) {
  const frag = document.createDocumentFragment();
  const dt = document.createElement("dt");
  dt.textContent = label;
  const dd = document.createElement("dd");
  dd.textContent = value == null || value === "" ? "–" : String(value);
  frag.append(dt, dd);
  return frag;
}

function formatBytes(n) {
  if (n == null) return "–";
  if (n < 1024) return n + " B";
  const units = ["KiB", "MiB", "GiB", "TiB"];
  let value = n / 1024;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit++;
  }
  return value.toFixed(value < 10 ? 1 : 0) + " " + units[unit];
}

function formatMs(ms) {
  return ms == null ? "–" : (ms < 10 ? ms.toFixed(1) : Math.round(ms)) + " ms";
}

// Times are shown in the browser's own time zone, with the zone named; the tooltip gives UTC, as the API and exports do.
const DATE_TIME = new Intl.DateTimeFormat([], { year: "numeric", month: "short", day: "numeric",
  hour: "2-digit", minute: "2-digit", timeZoneName: "short" });
const DAY = new Intl.DateTimeFormat([], { year: "numeric", month: "short", day: "numeric" });
const TIME_OF_DAY = new Intl.DateTimeFormat([], { hour: "2-digit", minute: "2-digit", second: "2-digit", timeZoneName: "short" });

function utcText(value) {
  return new Date(value).toISOString().slice(0, 19).replace("T", " ") + " UTC";
}

function timeNode(value) {
  if (!value) return "–";
  const time = document.createElement("time");
  time.dateTime = new Date(value).toISOString();
  time.title = utcText(value);
  time.textContent = DATE_TIME.format(new Date(value));
  return time;
}

/** Joins the parts that are present with a dot; a part is text or a list of texts and nodes. */
function fillMeta(element, parts) {
  element.replaceChildren(...parts.filter(Boolean).flatMap((part, i) => [i > 0 ? " · " : "", ...[].concat(part)]));
}

/* ---------- Object storage ---------- */

const storage = { usage: null, bucket: null, prefix: "" };

function files(count) {
  return count + " file" + (count === 1 ? "" : "s");
}

function storageMeter(u) {
  return limitMeter("File storage", u.usedBytes, u.limitBytes, formatBytes(u.usedBytes) + " of " + formatBytes(u.limitBytes) + " used");
}

function bucketsPath() {
  return projectsPath() + "/" + workspace.projectId + "/buckets";
}

async function loadStorage() {
  const section = document.getElementById("storage-section");
  section.hidden = false;
  const usageResponse = await apiFetch(orgPath() + "/storage/usage");
  storage.usage = usageResponse.ok ? await usageResponse.json() : null;
  const line = document.getElementById("storage-usage-line");
  if (storage.usage) {
    const u = storage.usage;
    line.textContent = files(u.objectCount) + " · one file may be up to " + formatBytes(u.maxObjectBytes)
      + " · storage: " + u.backend + (u.persistent ? "" : " (not permanent)");
    document.getElementById("storage-meter").replaceChildren(storageMeter(u));
  } else {
    document.getElementById("storage-meter").replaceChildren();
    line.textContent = await problemText(usageResponse);
  }
  const list = document.getElementById("bucket-list");
  if (!workspace.projectId) {
    list.replaceChildren(mutedItem("Choose or create a project first."));
    return;
  }
  const response = await apiFetch(bucketsPath());
  if (!response.ok) {
    list.replaceChildren(mutedItem(await problemText(response)));
    return;
  }
  const buckets = await response.json();
  if (buckets.length === 0) {
    list.replaceChildren(mutedItem("No buckets in this project yet. Create one with the form above."));
    return;
  }
  list.replaceChildren(...buckets.map(b => {
    const item = document.createElement("li");
    item.dataset.bucketId = b.id;
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    if (b.state === "ACTIVE") {
      const link = document.createElement("a");
      link.href = "#/storage/bucket/" + b.id;
      link.textContent = b.name;
      link.setAttribute("aria-label", "Open bucket " + b.name + ", " + files(b.objectCount));
      title.append(link);
    } else {
      title.textContent = b.name + " (" + plain(b.state).toLowerCase() + ")";
    }
    const meta = document.createElement("span");
    meta.className = "slug";
    meta.textContent = files(b.objectCount) + " · " + formatBytes(b.sizeBytes);
    name.append(title, meta);
    item.append(name);
    return item;
  }));
}

async function loadBucket(bucketId) {
  const section = document.getElementById("bucket-section");
  const response = await apiFetch(bucketsPath() + "/" + bucketId);
  section.hidden = false;
  closeShareLink();
  document.getElementById("object-error").textContent = "";
  if (!response.ok) {
    storage.bucket = null;
    setText("bucket-title", "Bucket");
    setText("bucket-meta", await problemText(response));
    document.getElementById("upload-form").hidden = true;
    document.getElementById("object-list").replaceChildren(mutedItem("Choose a bucket from the list of all buckets."));
    return;
  }
  const bucket = await response.json();
  storage.bucket = bucket;
  setText("bucket-title", bucket.name);
  setText("bucket-meta", files(bucket.objectCount) + " · " + formatBytes(bucket.sizeBytes) + " · " + bucketAccess(bucket.readRole, bucket.writeRole));
  const canUpload = roleAtLeast(bucket.writeRole) && bucket.state === "ACTIVE";
  document.getElementById("upload-form").hidden = !canUpload;
  if (!storage.usage) {
    const usage = await apiFetch(orgPath() + "/storage/usage");
    storage.usage = usage.ok ? await usage.json() : null;
  }
  setText("upload-limit", storage.usage ? "Up to " + formatBytes(storage.usage.maxObjectBytes) + "." : "");
  await loadObjects();
}

async function loadObjects() {
  const bucket = storage.bucket;
  const list = document.getElementById("object-list");
  if (!bucket) return;
  if (!roleAtLeast(bucket.readRole)) {
    list.replaceChildren(mutedItem("Your role cannot see this bucket's files. Only " + roleAndUp(bucket.readRole) + " can."));
    return;
  }
  const params = new URLSearchParams({ limit: "200" });
  if (storage.prefix) params.set("prefix", storage.prefix);
  const response = await apiFetch(bucketsPath() + "/" + bucket.id + "/objects?" + params.toString());
  if (!response.ok) {
    list.replaceChildren(mutedItem(await problemText(response)));
    return;
  }
  const objects = await response.json();
  if (objects.length === 0) {
    list.replaceChildren(mutedItem(storage.prefix ? "No file path starts with that text." : "This bucket is empty." + (roleAtLeast(bucket.writeRole) ? " Upload the first file above." : "")));
    return;
  }
  const canWriteBucket = roleAtLeast(bucket.writeRole);
  list.replaceChildren(...objects.map(o => {
    const item = document.createElement("li");
    item.dataset.objectId = o.id;
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = o.key;
    const meta = document.createElement("span");
    meta.className = "slug";
    fillMeta(meta, [formatBytes(o.sizeBytes), o.contentType, ["updated ", timeNode(o.updatedAt)]]);
    name.append(title, meta, idDetails(o.key, "SHA-256 checksum", o.sha256));
    const actions = document.createElement("span");
    actions.className = "actions";
    const download = button("Download", () => downloadObject(o), true);
    download.classList.add("neutral");
    download.setAttribute("aria-label", "Download " + o.key);
    const share = button("Share link", () => shareObject(o), true);
    share.classList.add("neutral");
    share.setAttribute("aria-label", "Create a share link for " + o.key);
    actions.append(download, share);
    if (canWriteBucket) {
      const remove = button("Delete", () => deleteObject(o), true);
      remove.setAttribute("aria-label", "Delete " + o.key);
      remove.classList.add("danger");
      actions.append(remove);
    }
    item.append(name, actions);
    return item;
  }));
}

async function signedLink(object, seconds) {
  const response = await apiFetch(bucketsPath() + "/" + storage.bucket.id + "/objects/" + object.id + "/signed-url", {
    method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ expiresInSeconds: seconds })
  });
  if (!response.ok) {
    document.getElementById("object-error").textContent = await problemText(response);
    return null;
  }
  return response.json();
}

/** Downloads through a one-minute signed link: the browser saves the attachment without leaving the page. */
async function downloadObject(object) {
  const link = await signedLink(object, 60);
  if (!link) return;
  const a = document.createElement("a");
  a.href = link.url;
  a.rel = "noopener";
  a.download = object.key.split("/").pop();
  document.body.append(a);
  a.click();
  a.remove();
}

async function shareObject(object) {
  const link = await signedLink(object, 3600);
  if (!link) return;
  document.getElementById("link-value").textContent = new URL(link.url, window.location.origin).toString();
  document.getElementById("link-expiry").replaceChildren(timeNode(link.expiresAt));
  document.getElementById("link-copy").textContent = "Copy";
  document.getElementById("link-box").hidden = false;
}

async function deleteObject(object) {
  if (!window.confirm("Delete " + object.key + "? This cannot be undone, and share links to it stop working.")) return;
  const response = await apiFetch(bucketsPath() + "/" + storage.bucket.id + "/objects/" + object.id, { method: "DELETE" });
  if (response.ok) notify(object.key + " deleted.");
  await loadBucket(storage.bucket.id);
  if (!response.ok) document.getElementById("object-error").textContent = await problemText(response);
}

async function uploadObject(event) {
  event.preventDefault();
  const form = event.target;
  const errorBox = document.getElementById("upload-error");
  errorBox.textContent = "";
  const file = form.elements.namedItem("file").files[0];
  if (!file) {
    errorBox.textContent = "Choose a file first.";
    return;
  }
  if (storage.usage && file.size > storage.usage.maxObjectBytes) {
    errorBox.textContent = "This file is larger than the limit of " + formatBytes(storage.usage.maxObjectBytes) + ".";
    return;
  }
  const prefix = form.elements.namedItem("prefix").value.trim().replace(/^\/+|\/+$/g, "");
  const key = (prefix ? prefix + "/" : "") + file.name;
  const submit = form.querySelector("button[type=submit]");
  submit.disabled = true;
  try {
    const response = await apiFetch(bucketsPath() + "/" + storage.bucket.id + "/objects?key=" + encodeURIComponent(key), {
      method: "PUT", headers: { "Content-Type": file.type || "application/octet-stream" }, body: file
    });
    if (!response.ok) {
      errorBox.textContent = await problemText(response);
      return;
    }
    form.reset();
    storage.usage = null;
    notify(key + " uploaded.");
    await loadBucket(storage.bucket.id);
  } catch (error) {
    errorBox.textContent = "Network error: the upload did not finish. Try again.";
  } finally {
    submit.disabled = false;
  }
}

function closeShareLink() {
  document.getElementById("link-box").hidden = true;
  document.getElementById("link-value").textContent = "";
}

function bindStorage() {
  document.getElementById("upload-form").addEventListener("submit", uploadObject);
  document.getElementById("object-filter").addEventListener("submit", event => {
    event.preventDefault();
    storage.prefix = event.target.elements.namedItem("prefix").value.trim();
    loadObjects();
  });
  document.getElementById("link-done").addEventListener("click", closeShareLink);
  document.getElementById("link-copy").addEventListener("click", event =>
    copyFrom(document.getElementById("link-value"), event.currentTarget));
}

/* ---------- Compute instance details ---------- */

async function loadInstance(resourceId) {
  const section = document.getElementById("instance-section");
  section.hidden = false;
  document.getElementById("instance-error").textContent = "";
  const response = await apiFetch(resourcesPath() + "/" + resourceId);
  const facts = document.getElementById("instance-facts");
  const actions = document.getElementById("instance-actions");
  if (!response.ok) {
    setText("instance-title", "Virtual machine");
    setText("instance-meta", await problemText(response));
    facts.replaceChildren();
    actions.replaceChildren();
    document.getElementById("instance-ops").replaceChildren(mutedItem("Choose a machine from the list of all virtual machines."));
    return;
  }
  const r = await response.json();
  setText("instance-title", r.name);
  document.getElementById("instance-meta").replaceChildren("Created ", timeNode(r.createdAt), " by " + memberLabel(r.createdBy));
  document.getElementById("instance-sim").hidden = !r.simulated;
  facts.replaceChildren(kv("State", plain(shownState(r))), kv("Power", plain(r.powerState) + (r.simulated ? " (simulated)" : "")),
    kv("Operating system", r.spec.image), kv("vCPUs", r.spec.vcpus), kv("Memory", r.spec.memoryGb + " GiB"), kv("Boot disk", r.spec.diskGb + " GiB"),
    kv("Provider", r.simulated ? r.provider + " (simulated)" : providerLabel(r)), kv("Provider id", r.providerResourceId),
    ...(r.address ? [kv("Address", r.address), kv("Sign in", "ssh ubuntu@" + r.address)] : []),
    ...(r.spec.subnet ? [kv("Subnet", r.spec.subnet)] : []),
    ...(shownState(r) !== r.state ? [kv("Free machine", capacityWaitText(r.activeOperation))] : []),
    ...(r.failureReason ? [kv("Last error", r.failureReason)] : []));
  const reload = () => loadInstance(resourceId);
  const buttons = [];
  if (canWrite() && !r.activeOperation && r.state === "ACTIVE") buttons.push(...powerActions(r, reload));
  if (canWrite() && (r.activeOperation ? r.activeOperation.waitingForCapacity : r.state === "ACTIVE" || r.state === "FAILED")) {
    const remove = button("Delete", async () => {
      if (!window.confirm("Delete " + r.name + "? This cannot be undone.")) return;
      const del = await apiFetch(resourcesPath() + "/" + r.id, { method: "DELETE" });
      if (!del.ok) {
        document.getElementById("instance-error").textContent = await problemText(del);
        return;
      }
      notify(r.name + " is being deleted.");
      window.location.hash = "#/compute";
    }, true);
    remove.classList.add("danger");
    remove.setAttribute("aria-label", "Delete " + r.name);
    buttons.push(remove);
  }
  actions.replaceChildren(...buttons);
  const ops = await apiFetch(resourcesPath() + "/" + r.id + "/operations");
  const opList = document.getElementById("instance-ops");
  if (ops.ok) {
    const history = (await ops.json()).slice().reverse();
    opList.replaceChildren(...history.map(o => {
      const item = document.createElement("li");
      const name = document.createElement("span");
      name.className = "org-name";
      const title = document.createElement("span");
      title.textContent = plain(o.kind);
      const meta = document.createElement("span");
      meta.className = "slug";
      fillMeta(meta, [[timeNode(o.createdAt)], o.attempts > 1 ? o.attempts + " attempts" : null, o.lastError]);
      name.append(title, meta);
      item.append(name, stateChip(o.state));
      return item;
    }));
  }
  if (r.activeOperation && parseRoute().id === resourceId) {
    setTimeout(() => { if (parseRoute().id === resourceId) loadInstance(resourceId); }, refreshDelay([r.activeOperation]));
  }
}

/* ---------- Identity & Access ---------- */

async function loadIam(route) {
  if (!currentOrg() && route.key !== "iam/roles") return;
  const admin = roleAtLeast("ADMIN");
  if (route.key === "iam") {
    document.getElementById("iam-overview").hidden = false;
    setText("iam-role", plain(myRole()));
    const members = await apiFetch(orgPath() + "/members");
    setText("iam-members", members.ok ? String((await members.json()).length) : "–");
    if (admin) {
      const accounts = await apiFetch(orgPath() + "/service-accounts");
      setText("iam-sa", accounts.ok ? String((await accounts.json()).length) : "–");
    } else {
      setText("iam-sa", "Admins only");
    }
    setText("iam-provider", auth.config && auth.config.issuer ? new URL(auth.config.issuer).host : "–");
  } else if (route.key === "iam/users") {
    await loadMembersPage();
  } else if (route.key === "iam/roles") {
    await loadRoles();
  } else if (route.key === "iam/service-accounts" || route.key === "iam/api-keys") {
    document.getElementById("iam-admin-note").hidden = admin;
    await loadServiceAccounts();
  } else if (route.key === "iam/policies") {
    await loadPolicyPage();
  } else if (route.key === "iam/audit") {
    document.getElementById("iam-admin-note").hidden = admin;
    if (admin) await loadAudit();
  }
}

async function loadMembersPage() {
  document.getElementById("iam-users").hidden = false;
  const admin = roleAtLeast("ADMIN");
  document.getElementById("member-form").hidden = !admin;
  document.getElementById("invite-area").hidden = !admin;
  setText("invite-done", "");
  setText("invite-error", "");
  if (admin) loadInvitations();
  const list = document.getElementById("member-list");
  const response = await apiFetch(orgPath() + "/members");
  if (!response.ok) {
    list.replaceChildren(mutedItem(await problemText(response)));
    return;
  }
  const members = await response.json();
  list.replaceChildren(...members.map(m => {
    const item = document.createElement("li");
    item.dataset.userId = m.userId;
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = (m.displayName || m.email || "Unnamed user") + (workspace.me && m.userId === workspace.me.id ? " (you)" : "");
    const meta = document.createElement("span");
    meta.className = "slug";
    meta.textContent = m.email || "No email on file";
    name.append(title, meta, idDetails(m.email || m.displayName || "unnamed user", "User id", m.userId));
    item.append(name);
    const self = workspace.me && m.userId === workspace.me.id;
    const ownerOnly = m.role === "OWNER" && myRole() !== "OWNER";
    if (admin && !self && !ownerOnly) {
      const select = document.createElement("select");
      select.className = "inline-select";
      select.setAttribute("aria-label", "Role of " + (m.email || m.userId));
      ["VIEWER", "MEMBER", "ADMIN", "OWNER"].forEach(role => {
        if (role === "OWNER" && myRole() !== "OWNER") return;
        select.append(option(role, plain(role)));
      });
      select.value = m.role;
      select.addEventListener("change", () => setMemberRole(m.userId, select.value, m.role));
      const label = m.email || m.displayName || m.userId;
      const remove = button("Remove", () => removeMember(m.userId, label), true);
      remove.setAttribute("aria-label", "Remove " + label);
      remove.classList.add("danger");
      const actions = document.createElement("span");
      actions.className = "actions";
      actions.append(select, remove);
      item.append(actions);
    } else {
      const role = document.createElement("span");
      role.className = "role";
      role.textContent = plain(m.role);
      item.append(role);
    }
    return item;
  }));
}

async function loadInvitations() {
  const response = await apiFetch(orgPath() + "/invitations");
  const list = document.getElementById("invitation-list");
  if (!response.ok) {
    list.replaceChildren(mutedItem(await problemText(response)));
    return;
  }
  const invitations = await response.json();
  if (invitations.length === 0) {
    list.replaceChildren(mutedItem("No invitations yet. Invite someone with the form above."));
    return;
  }
  list.replaceChildren(...invitations.map(i => {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = i.email;
    const meta = document.createElement("span");
    meta.className = "slug";
    fillMeta(meta, ["as " + plain(i.role).toLowerCase(), ["invited ", timeNode(i.createdAt)],
      ["PENDING", "EXPIRED"].includes(i.state) ? [i.state === "EXPIRED" ? "expired " : "expires ", timeNode(i.expiresAt)] : null]);
    name.append(title, meta);
    item.append(name, stateChip(i.state));
    if (i.state === "PENDING") {
      const withdraw = button("Withdraw", () => withdrawInvitation(i), true);
      withdraw.setAttribute("aria-label", "Withdraw the invitation for " + i.email);
      item.append(withdraw);
    }
    return item;
  }));
}

async function inviteMember(event) {
  event.preventDefault();
  const form = event.target;
  const submit = form.querySelector("button[type=submit]");
  setText("invite-error", "");
  setText("invite-done", "");
  submit.disabled = true;
  try {
    const email = form.elements.namedItem("inviteEmail").value.trim();
    const response = await apiFetch(orgPath() + "/invitations", {
      method: "POST", headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ email, role: form.elements.namedItem("inviteRole").value })
    });
    if (!response.ok) {
      setText("invite-error", await problemText(response));
      return;
    }
    form.reset();
    setText("invite-done", "Invitation saved. No email is sent: tell " + email + " to sign in to this console with that address and accept it.");
    await loadInvitations();
  } finally {
    submit.disabled = false;
  }
}

async function withdrawInvitation(invitation) {
  if (!window.confirm("Withdraw the invitation for " + invitation.email + "?")) return;
  const response = await apiFetch(orgPath() + "/invitations/" + invitation.id, { method: "DELETE" });
  if (response.ok) notify("Invitation withdrawn.");
  setText("invite-error", response.ok ? "" : await problemText(response));
  await loadInvitations();
}

async function setMemberRole(userId, role, previous) {
  const errorBox = document.getElementById("member-form-error");
  errorBox.textContent = "";
  if (role !== previous && !window.confirm("Change this member's role from " + plain(previous) + " to " + plain(role) + "?")) {
    await loadMembersPage();
    return;
  }
  const response = await apiFetch(orgPath() + "/members/" + encodeURIComponent(userId), {
    method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ role })
  });
  if (response.ok) notify("Role changed to " + plain(role) + ".");
  else errorBox.textContent = await problemText(response);
  await loadMembersPage();
}

async function removeMember(userId, label) {
  if (!window.confirm("Remove " + label + " from this organization? They lose access at once.")) return;
  const response = await apiFetch(orgPath() + "/members/" + encodeURIComponent(userId), { method: "DELETE" });
  document.getElementById("member-form-error").textContent = response.ok ? "" : await problemText(response);
  if (response.ok) notify(label + " removed.");
  await loadMembersPage();
}

async function addMember(event) {
  event.preventDefault();
  const form = event.target;
  const userId = form.elements.namedItem("userId").value.trim();
  const errorBox = document.getElementById("member-form-error");
  if (!/^[0-9a-fA-F-]{36}$/.test(userId)) {
    errorBox.textContent = "Enter the person's user id (shown under Settings once they have signed in).";
    return;
  }
  errorBox.textContent = "";
  const response = await apiFetch(orgPath() + "/members/" + encodeURIComponent(userId), {
    method: "PUT", headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ role: form.elements.namedItem("role").value })
  });
  if (!response.ok) {
    errorBox.textContent = await problemText(response);
    return;
  }
  form.reset();
  notify("Member added.");
  await loadMembersPage();
}

/** Plain words with the API's own code underneath, so it can still be matched with exports and the CLI. */
function withCode(text, code) {
  const wrap = document.createElement("span");
  wrap.className = "with-code";
  const small = document.createElement("code");
  small.textContent = code;
  wrap.append(text, small);
  return wrap;
}

async function loadRoles() {
  document.getElementById("iam-roles").hidden = false;
  const response = await apiFetch("/api/v1/iam/roles");
  if (!response.ok) {
    document.getElementById("role-list").replaceChildren(mutedItem(await problemText(response)));
    return;
  }
  const model = await response.json();
  document.getElementById("role-list").replaceChildren(...model.roles.map(r => {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = plain(r.role);
    const meta = document.createElement("span");
    meta.className = "slug";
    meta.textContent = plainRoles(r.description);
    name.append(title, meta);
    item.append(name);
    if (r.role === myRole()) {
      const mine = document.createElement("span");
      mine.className = "role";
      mine.textContent = "Your role";
      item.append(mine);
    }
    return item;
  }));
  fillTable("permission-table", model.permissions.map(p => row(
    cell(withCode(plainRoles(p.description), p.action)), cell(plain(p.minimumRole)),
    cell([p.peopleOnly ? "People only, not service accounts" : null,
      p.scope === "BUCKET" ? "Also follows the bucket's own rule" : null].filter(Boolean).join(" · ")), cell(plain(p.service)))));
}

/* The policy form covers every setting of the API's policy; the JSON editor below it edits the same document. */

function checkRow(value, label, checked) {
  const wrap = document.createElement("label");
  wrap.className = "check-row";
  const input = document.createElement("input");
  input.type = "checkbox";
  input.value = value;
  input.checked = checked;
  const text = document.createElement("span");
  text.textContent = label;
  wrap.append(input, text);
  return wrap;
}

/** Offers what the catalogue knows plus anything the stored policy already names, so saving never drops a value. */
function fillChecks(id, known, chosen, labelOf, allWhenNull) {
  const values = [...new Set([...known, ...(chosen || [])])];
  document.getElementById(id).replaceChildren(...values.map(v => checkRow(v, labelOf(v), chosen ? chosen.includes(v) : allWhenNull)));
}

function checkedValues(id) {
  const boxes = [...document.querySelectorAll("#" + id + " input")];
  return { values: boxes.filter(b => b.checked).map(b => b.value), all: boxes.every(b => b.checked) };
}

function numberOrNull(id) {
  const value = document.getElementById(id).value;
  return value === "" ? null : Number(value);
}

function showApprovalChoices() {
  document.getElementById("policy-some").hidden = document.getElementById("policy-always").checked;
}

function fillPolicyForm(policy) {
  const types = (workspace.types || []).map(t => t.type);
  const vm = (workspace.types || []).find(t => t.type === "compute.vm");
  const images = vm ? vm.fields.find(f => f.name === "image").choices : [];
  const approval = policy.approval || {};
  const put = (id, value) => { document.getElementById(id).value = value == null ? "" : value; };
  fillChecks("policy-types", types, policy.allowedTypes, typeLabel, true);
  fillChecks("policy-images", images, policy.allowedImages, v => v, true);
  fillChecks("policy-approval-types", types, approval.types, typeLabel, false);
  put("policy-max-vcpus", policy.maxVcpusPerVm);
  put("policy-max-memory", policy.maxMemoryGbPerVm);
  put("policy-approval-vcpus", approval.vcpusAbove);
  put("policy-approval-memory", approval.memoryGbAbove);
  put("policy-ttl", policy.approvalTtlHours);
  document.getElementById("policy-always").checked = !!approval.always;
  showApprovalChoices();
}

/** The form as the API's policy document; settings left open are not sent. */
function readPolicyForm() {
  const types = checkedValues("policy-types");
  const images = checkedValues("policy-images");
  const approval = {
    always: document.getElementById("policy-always").checked,
    types: checkedValues("policy-approval-types").values,
    vcpusAbove: numberOrNull("policy-approval-vcpus"),
    memoryGbAbove: numberOrNull("policy-approval-memory")
  };
  const needsApproval = approval.always || approval.types.length > 0 || approval.vcpusAbove !== null || approval.memoryGbAbove !== null;
  const policy = {
    allowedTypes: types.all ? null : types.values,
    allowedImages: images.all ? null : images.values,
    maxVcpusPerVm: numberOrNull("policy-max-vcpus"),
    maxMemoryGbPerVm: numberOrNull("policy-max-memory"),
    approval: needsApproval ? approval : null,
    approvalTtlHours: numberOrNull("policy-ttl")
  };
  return withoutNulls(policy);
}

function withoutNulls(value) {
  return Object.fromEntries(Object.entries(value).filter(([, v]) => v !== null)
    .map(([k, v]) => [k, v && typeof v === "object" && !Array.isArray(v) ? withoutNulls(v) : v]));
}

async function loadPolicyPage() {
  document.getElementById("iam-policies").hidden = false;
  await loadCatalogue();
  const response = await apiFetch(orgPath() + "/policy");
  const summary = document.getElementById("policy-summary");
  const editors = [document.getElementById("policy-form"), document.getElementById("policy-advanced")];
  if (!response.ok) {
    summary.textContent = await problemText(response);
    editors.forEach(e => { e.hidden = true; });
    return;
  }
  const view = await response.json();
  const admin = roleAtLeast("ADMIN");
  summary.replaceChildren(...(view.isDefault ? ["The default policy applies: everything may be created and nothing needs an approval."]
    : [policySentence(view.policy) === "no restrictions" ? "No restrictions: everything may be created and nothing needs an approval. Last changed "
      : "Custom policy, last changed ", timeNode(view.updatedAt), " by " + memberLabel(view.updatedBy) + "."]));
  if (!admin) summary.append(" Only admins can change it.", ...(view.isDefault ? [] : [" Rules: " + policySentence(view.policy) + "."]));
  editors.forEach(e => { e.hidden = !admin; });
  setText("policy-error", "");
  setText("policy-json-error", "");
  fillPolicyForm(view.policy || {});
  document.getElementById("policy-json").value = JSON.stringify(withoutNulls(view.policy || {}), null, 2);
}

/** Saves a whole policy; the entered values stay in place when the server refuses them. */
async function putPolicy(policy, question, errorId) {
  setText("policy-error", "");
  setText("policy-json-error", "");
  if (!window.confirm(question)) return;
  const response = await apiFetch(orgPath() + "/policy", {
    method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify(policy)
  });
  if (!response.ok) {
    setText(errorId, await problemText(response));
    return;
  }
  notify("Access policy saved.");
  await loadPolicyPage();
}

function bindPolicy() {
  document.getElementById("policy-always").addEventListener("change", showApprovalChoices);
  document.getElementById("policy-form").addEventListener("submit", event => {
    event.preventDefault();
    const policy = readPolicyForm();
    const nothing = policy.allowedTypes && policy.allowedTypes.length === 0;
    return putPolicy(policy, nothing ? "Every kind is unticked, so nobody can create anything. Save this policy?"
      : "Save this policy? It applies to everything created from now on.", "policy-error");
  });
  document.getElementById("policy-reset").addEventListener("click", () =>
    putPolicy({}, "Restore the default policy? Everything may then be created without an approval.", "policy-error"));
  document.getElementById("policy-json-form").addEventListener("submit", event => {
    event.preventDefault();
    let policy;
    try {
      policy = JSON.parse(document.getElementById("policy-json").value || "{}");
    } catch (error) {
      setText("policy-json-error", "This is not valid JSON.");
      return;
    }
    return putPolicy(policy, "Replace the whole policy with this JSON?", "policy-json-error");
  });
}

const ACTION_LABELS = {
  "api_key.create": "Created an API key", "api_key.revoke": "Revoked an API key",
  "approval.approve": "Approved a request", "approval.expire": "Request expired", "approval.reject": "Rejected a request",
  "approval.request": "Asked for approval", "approval.withdraw": "Withdrew a request", "audit.export": "Exported the audit log",
  "invitation.accept": "Accepted an invitation", "invitation.create": "Invited someone", "invitation.decline": "Declined an invitation",
  "invitation.withdraw": "Withdrew an invitation", "membership.remove": "Removed a member", "membership.set_role": "Set a member's role",
  "operation.cancel": "Asked to cancel an operation", "operation.cancelled": "Operation cancelled", "operation.failed": "Operation failed",
  "organization.create": "Created the organization", "organization.rename": "Renamed the organization", "policy.update": "Changed the access policy",
  "project.create": "Created a project", "project.rename": "Renamed a project", "resource.create": "Asked to create a resource",
  "resource.delete": "Asked to delete a resource", "resource.provisioned": "Resource created", "resource.deprovisioned": "Resource deleted",
  "resource.start": "Asked to start a machine", "resource.stop": "Asked to stop a machine", "resource.restart": "Asked to restart a machine",
  "resource.started": "Machine started", "resource.stopped": "Machine stopped", "resource.restarted": "Machine restarted",
  "service_account.create": "Created a service account", "service_account.disable": "Disabled a service account",
  "storage.object.put": "Uploaded a file", "storage.object.delete": "Deleted a file", "storage.object.sign": "Created a download link"
};
const UUID_IN_TEXT = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/gi;

function plainRoles(text) {
  return text.replace(/\b(OWNER|ADMIN|MEMBER|VIEWER)\b/g, role => role.toLowerCase());
}

function auditTime(value) {
  const time = timeNode(value);
  const day = document.createElement("span");
  day.textContent = DAY.format(new Date(value));
  const clock = document.createElement("span");
  clock.textContent = TIME_OF_DAY.format(new Date(value));
  time.className = "two-lines";
  time.replaceChildren(day, " ", clock);
  return time;
}

/** What the event was about: names where the console knows them, otherwise a short id; the full one is under "Details". */
function auditTarget(event) {
  const names = { ...workspace.members };
  if (workspace.me) names[workspace.me.id] = "you";
  workspace.organizations.forEach(o => { names[o.id] = o.name; });
  (workspace.projects || []).forEach(p => { names[p.id] = p.name; });
  serviceAccounts.accounts.forEach(a => { names[a.id] = a.name; });
  const wrap = document.createElement("span");
  wrap.className = "with-code";
  const id = (event.targetId || "").replace(UUID_IN_TEXT, u => names[u] || u.slice(0, 8) + "…")
    .replace(/ -> /, " to ");
  const text = [plain(event.targetType).replace("Api key", "API key"), plainRoles(id)].filter(Boolean).join(" ");
  wrap.append(text);
  if (id !== (event.targetId || "")) wrap.append(idDetails(text, "Full id", event.targetId));
  return wrap;
}

function auditOutcome(event) {
  const wrap = document.createElement("span");
  wrap.className = "with-code";
  const chip = stateChip(event.action === "operation.failed" ? "FAILED" : event.outcome);
  wrap.append(chip);
  if (event.detail) {
    const detail = document.createElement("span");
    detail.textContent = plainRoles(event.detail);
    wrap.append(detail);
  }
  return wrap;
}

async function loadAudit() {
  document.getElementById("iam-audit").hidden = false;
  const errorBox = document.getElementById("audit-error");
  errorBox.textContent = "";
  const response = await apiFetch(orgPath() + "/audit-events?limit=100");
  if (!response.ok) {
    fillTable("audit-table", []);
    errorBox.textContent = await problemText(response);
    return;
  }
  const events = await response.json();
  fillTable("audit-table", events.map(e => row(cell(auditTime(e.occurredAt)), cell(e.actorUserId ? memberLabel(e.actorUserId) : "the platform"),
    cell(withCode(ACTION_LABELS[e.action] || plain(e.action.replace(/\./g, " ")), e.action)), cell(auditTarget(e)),
    cell(auditOutcome(e)))));
}

async function exportAudit() {
  const response = await apiFetch(orgPath() + "/audit-events/export?format=csv", { headers: { Accept: "text/csv" } });
  if (!response.ok) {
    document.getElementById("audit-error").textContent = await problemText(response);
    return;
  }
  const url = URL.createObjectURL(await response.blob());
  const a = document.createElement("a");
  a.href = url;
  a.download = "audit-" + (currentOrg() ? currentOrg().slug : "org") + ".csv";
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/* ---------- Monitoring ---------- */

async function loadMonitoring() {
  const section = document.getElementById("monitoring-section");
  section.hidden = false;
  const response = await apiFetch("/api/v1/platform/monitoring");
  if (!response.ok) {
    fillTable("health-table", [row(cell(await problemText(response)))]);
    return;
  }
  const m = await response.json();
  renderNavStatuses(m.services);
  rememberSetupHint(m.services);
  fillTable("health-table", m.services.map(s => {
    const status = document.createElement("div");
    status.className = "chips";
    status.append(statusPill(s.status));
    if (s.simulated) {
      const sim = document.createElement("span");
      sim.className = "sim";
      sim.textContent = "Simulated";
      status.append(sim);
    }
    const checks = cell(checkList(s.checks));
    const link = document.createElement("a");
    link.href = SERVICE_ROUTES[s.id] || "#/";
    link.textContent = s.name;
    return row(cell(link), cell(status), checks);
  }));
  const h = m.http;
  document.getElementById("http-stats").replaceChildren(
    statTile("API requests", h ? h.requests : null),
    statTile("Requests that failed here", h && h.serverErrorRate != null ? (h.serverErrorRate * 100).toFixed(2) + " %" : null),
    statTile("Requests refused (4xx)", h ? h.clientErrors : null),
    statTile("Average response", h ? formatMs(h.meanMs) : null),
    statTile("Slowest recent response", h ? formatMs(h.maxMs) : null));
  fillTable("endpoint-table", (m.endpoints || []).map(e => row(
    cell(e.method + " " + e.uri, "mono"), cell(e.requests), cell(e.serverErrors), cell(formatMs(e.meanMs)), cell(formatMs(e.maxMs)))));
  const r = m.resources || {};
  const o = m.operations || {};
  document.getElementById("runtime-stats").replaceChildren(
    statTile("Running for", r.uptimeSeconds != null ? Math.floor(r.uptimeSeconds / 3600) + " h " + Math.floor((r.uptimeSeconds % 3600) / 60) + " min" : null),
    statTile("Database connections", r.databaseConnectionsActive != null ? r.databaseConnectionsActive + " / " + r.databaseConnectionsMax : null),
    statTile("Memory in use", r.heapUsedBytes != null ? formatBytes(r.heapUsedBytes) : null),
    statTile("Tasks waiting", o.pending),
    statTile("Tasks running", o.running),
    statTile("Provider retries", o.retries));
}

/* ---------- Usage (BIL-01): measured lifetime of resources, no prices ---------- */

/** The chosen period; months are UTC months, as in the API. */
function usageWindow(period) {
  const now = new Date();
  const month = offset => new Date(Date.UTC(now.getUTCFullYear(), now.getUTCMonth() + offset, 1));
  if (period === "month") return { from: month(0), to: now };
  if (period === "last-month") return { from: month(-1), to: month(0) };
  return { from: new Date(now.getTime() - Number(period) * 86400000), to: now };
}

function formatHours(seconds) {
  const hours = seconds / 3600;
  if (seconds > 0 && hours < 0.1) return "under 0.1";
  return hours.toLocaleString([], { maximumFractionDigits: hours < 100 ? 1 : 0 });
}

async function loadUsage() {
  const admin = roleAtLeast("ADMIN");
  document.getElementById("iam-admin-note").hidden = admin || !currentOrg();
  if (!admin) return;
  document.getElementById("usage-section").hidden = false;
  setText("usage-error", "");
  const period = document.getElementById("usage-period").value;
  const orgAtStart = workspace.orgId;
  const range = usageWindow(period);
  await loadCatalogue();
  const response = await apiFetch(orgPath() + "/usage?" + new URLSearchParams({ from: range.from.toISOString(), to: range.to.toISOString() }));
  // Another organization or period was chosen meanwhile: its own request fills the page.
  if (workspace.orgId !== orgAtStart || document.getElementById("usage-period").value !== period) return;
  const empty = document.getElementById("usage-empty");
  const table = document.getElementById("usage-table-wrap");
  if (!response.ok) {
    document.getElementById("usage-stats").replaceChildren();
    empty.hidden = true;
    table.hidden = true;
    setText("usage-error", await problemText(response));
    return;
  }
  const report = await response.json();
  const utcDay = value => new Intl.DateTimeFormat([], { year: "numeric", month: "short", day: "numeric", timeZone: "UTC" }).format(new Date(value));
  setText("usage-range", "How long each resource existed from " + utcDay(report.from) + " to " + utcDay(new Date(report.to).getTime() - 1)
    + " (UTC). There are no prices and nothing is charged.");
  document.getElementById("usage-stats").replaceChildren(
    statTile("Resources", report.lines.reduce((sum, l) => sum + l.resources, 0)),
    statTile("Real hours", formatHours(report.billableResourceSeconds)),
    statTile("Simulated hours", formatHours(report.simulatedResourceSeconds)));
  empty.hidden = report.lines.length > 0;
  table.hidden = report.lines.length === 0;
  empty.textContent = "Nothing existed in this period. A resource counts from the moment it is ready until it is deleted.";
  const projects = Object.fromEntries((workspace.projects || []).map(p => [p.id, p.name]));
  const lines = report.lines.slice().sort((a, b) => b.resourceSeconds - a.resourceSeconds);
  fillTable("usage-table", lines.map(l => {
    const kind = document.createElement("span");
    kind.className = l.simulated ? "sim" : "";
    kind.textContent = l.simulated ? "Simulated" : "Real";
    return row(cell(projects[l.projectId] || "Project " + l.projectId.slice(0, 8) + "…"), cell(typeLabel(l.resourceType)),
      cell(l.resources, "num"), cell(formatHours(l.resourceSeconds), "num"), cell(kind));
  }));
}

/* ---------- Settings ---------- */

async function loadSettings() {
  document.getElementById("settings-section").hidden = false;
  const me = workspace.me || {};
  const config = auth.config || {};
  document.getElementById("settings-facts").replaceChildren(
    kv("Signed in as", me.email || me.displayName),
    kv("Your user id", me.id),
    kv("Sign-in provider", config.issuer),
    kv("Sign-in client", config.clientId),
    kv("Times are shown in", Intl.DateTimeFormat().resolvedOptions().timeZone + " (from this browser)"),
    kv("Organization", currentOrg() ? currentOrg().name + " (" + plain(currentOrg().role) + ")" : null),
    kv("Organization id", currentOrg() ? currentOrg().id : null));
  const copy = button("Copy id", copyUserId);
  copy.className = "btn btn-secondary";
  document.querySelectorAll("#settings-facts dd")[1].append(" ", copy);
  const list = document.getElementById("settings-quotas");
  if (!currentOrg()) {
    list.replaceChildren(emptyNote("Create or join an organization first."));
    return;
  }
  const [quotas, usage] = await Promise.all([apiFetch(orgPath() + "/quotas"), apiFetch(orgPath() + "/storage/usage")]);
  const items = [];
  if (quotas.ok) (await quotas.json()).forEach(q => items.push(limitMeter(q.description, q.used, q.limit, q.used + " of " + q.limit + " used")));
  if (usage.ok) items.push(storageMeter(await usage.json()));
  list.replaceChildren(...(items.length ? items : [emptyNote("The limits could not be loaded.")]));
}

async function copyUserId(event) {
  try {
    await navigator.clipboard.writeText(workspace.me.id);
    event.target.textContent = "Copied";
  } catch (error) {
    event.target.textContent = "Copy failed: select the id by hand";
  }
}

function bindPages() {
  bindStorage();
  document.getElementById("org-needed-copy").addEventListener("click", copyUserId);
  document.getElementById("member-form").addEventListener("submit", addMember);
  document.getElementById("invite-form").addEventListener("submit", inviteMember);
  bindPolicy();
  document.getElementById("usage-period").addEventListener("change", loadUsage);
  document.getElementById("signin-needed-button").addEventListener("click", () => startSignIn(false));
  document.getElementById("audit-export").addEventListener("click", exportAudit);
  document.getElementById("monitoring-refresh").addEventListener("click", loadMonitoring);
}

bindPages();
applyRoute();

initAuth();
