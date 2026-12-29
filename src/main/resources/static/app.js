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
const SERVICE_ROUTES = { identity: "#/iam", compute: "#/compute", storage: "#/storage", network: "#/network", observability: "#/monitoring" };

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
  summary.textContent = "Checks";
  more.append(summary, checkList(service.checks));
  card.append(top, body, more);
  return card;
}

function renderNavStatuses(services) {
  services.forEach(service => {
    const badge = document.querySelector("[data-status-for='" + service.id + "']");
    if (!badge) return;
    badge.textContent = service.simulated ? "Simulated" : (STATUS_LABELS[service.status] || service.status);
    badge.className = "nav-status status-" + service.status;
    badge.hidden = false;
  });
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
    const available = services.filter(service => service.status === "operational").length;
    setText("stat-total", String(services.length));
    setText("stat-available", String(available));
    setText("stat-planned", String(services.length - available));
    if (data.release) setText("release", data.release);
    if (data.environment) setText("environment", data.environment.replace(/-/g, " "));
    updated.textContent = "Updated " + new Date(data.generatedAt).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", timeZoneName: "short" });
    updated.title = utcText(data.generatedAt);
  } catch (error) {
    const empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "Unable to load platform status. Check that the API is running.";
    target.replaceChildren(empty);
    updated.textContent = "API unavailable";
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
      showAuthError("Sign-in failed: " + params.get("error"));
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

function renderOrganizations(organizations) {
  const list = document.getElementById("org-list");
  if (organizations.length === 0) {
    const empty = document.createElement("li");
    empty.className = "muted";
    empty.textContent = "You are not a member of any organization yet. Create your first one below.";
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
    role.textContent = org.role;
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
const workspace = { organizations: [], orgId: null, projectId: null, types: null, providers: null, pollTimer: null, me: null, members: {}, typeFilter: null };
const IN_FLIGHT = ["REQUESTED", "PROVISIONING", "DELETING"];
const QUOTA_LABELS = {
  "compute.vm.count": ["VMs", ""], "compute.vcpus": ["vCPUs", ""], "compute.memory-gb": ["Memory", " GiB"],
  "storage.bucket.count": ["Buckets", ""], "resources.total": ["Total", ""]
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
  select.replaceChildren(...organizations.map(o => option(o.id, o.name + " (" + o.role + ")")));
  select.value = workspace.orgId;
  await Promise.all([loadProjects(), loadServiceAccounts()]);
}

async function loadProjects(selectId) {
  await loadMembers();
  const projectForm = document.getElementById("project-form");
  projectForm.hidden = !canWrite();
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

function specSummary(spec) {
  return Object.entries(spec || {}).map(([k, v]) => k + " " + v).join(" · ");
}

/** The provider that would create a type (the server picks the first enabled one by id). */
function providerForType(type) {
  return (workspace.providers || []).find(p => (p.supportedTypes || []).includes(type));
}

function inFilter(type) {
  return !workspace.typeFilter || workspace.typeFilter.includes(type);
}

function renderResources(allResources) {
  const list = document.getElementById("resource-list");
  const resources = allResources.filter(r => inFilter(r.type));
  document.getElementById("network-names").replaceChildren(...allResources
    .filter(r => r.type === "network.vpc" && r.state === "ACTIVE").map(r => option(r.name, r.name)));
  const offered = (workspace.types || []).filter(t => inFilter(t.type));
  document.getElementById("simulated-note").hidden = !resources.some(r => r.simulated)
    && !offered.some(t => (providerForType(t.type) || {}).simulated);
  if (resources.length === 0) {
    const empty = document.createElement("li");
    empty.className = "muted";
    empty.textContent = workspace.typeFilter ? "No resources of this kind in this project yet." : "No resources in this project yet.";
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
    const type = (workspace.types || []).find(t => t.type === r.type);
    const op = r.activeOperation;
    const approval = r.pendingApproval;
    let progress = approval ? " · waiting for approval: " + approval.reasons.join("; ") : "";
    if (op) {
      progress = " · " + op.kind.toLowerCase() + " " + op.state.toLowerCase()
        + (op.attempts > 0 ? " (attempt " + op.attempts + " of " + op.maxAttempts + ")" : "")
        + (op.cancelRequested ? ", cancel requested" : "")
        + (op.lastError ? ": " + op.lastError : "");
    }
    meta.textContent = (type ? type.displayName : r.type) + " · " + specSummary(r.spec)
      + (r.powerState ? " · " + r.powerState.toLowerCase() : "") + progress
      + (r.failureReason ? " · " + r.failureReason : "");
    name.append(title, meta);
    const state = document.createElement("span");
    state.className = "state state-" + r.state;
    state.textContent = r.state;
    item.append(name);
    if (r.simulated) {
      const sim = document.createElement("span");
      sim.className = "sim";
      sim.textContent = "Simulated";
      sim.title = "Created by the local simulator: no real infrastructure exists";
      item.append(sim);
    }
    item.append(state);
    if (approval && (canAdmin() || (workspace.me && approval.requestedBy === workspace.me.id))) {
      const withdraw = button("Withdraw", () => decideApproval(approval, "withdraw"), true);
      withdraw.setAttribute("aria-label", "Withdraw the approval request for " + r.name);
      item.append(withdraw);
    } else if (canWrite() && op && op.kind === "CREATE" && !op.cancelRequested) {
      const cancel = button("Cancel", () => cancelOperation(op), true);
      cancel.setAttribute("aria-label", "Cancel creating " + r.name);
      item.append(cancel);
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
        const remove = button("Delete", () => deleteResource(r), true);
        remove.setAttribute("aria-label", "Delete " + r.name);
        actions.append(remove);
      }
      if (actions.childElementCount > 0) item.append(actions);
    }
    return item;
  }));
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
  const p = view && view.policy;
  if (!p || view.isDefault) {
    line.hidden = true;
    return;
  }
  const parts = [];
  if (p.allowedTypes) parts.push("types: " + p.allowedTypes.join(", "));
  if (p.allowedImages) parts.push("images: " + p.allowedImages.join(", "));
  if (p.maxVcpusPerVm) parts.push("max " + p.maxVcpusPerVm + " vCPUs per VM");
  if (p.maxMemoryGbPerVm) parts.push("max " + p.maxMemoryGbPerVm + " GiB per VM");
  const a = p.approval;
  if (a && a.always) parts.push("every create needs an approval");
  else if (a) {
    const rules = [];
    if (a.types && a.types.length) rules.push(a.types.join(", "));
    if (a.vcpusAbove != null) rules.push("more than " + a.vcpusAbove + " vCPUs");
    if (a.memoryGbAbove != null) rules.push("more than " + a.memoryGbAbove + " GiB");
    if (rules.length) parts.push("approval needed for " + rules.join(" or "));
  }
  line.textContent = "Organization policy: " + (parts.length ? parts.join(" · ") : "no restrictions");
  line.hidden = false;
}

function renderApprovals(requests) {
  const area = document.getElementById("approval-area");
  const pending = requests.filter(a => a.projectId === workspace.projectId);
  area.hidden = pending.length === 0;
  document.getElementById("approval-list").replaceChildren(...pending.map(a => {
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = (a.resourceName || "resource") + " · requested by " + memberLabel(a.requestedBy);
    const meta = document.createElement("span");
    meta.className = "slug";
    fillMeta(meta, [a.resourceType, specSummary(a.spec), a.reasons.join("; "), ["expires ", timeNode(a.expiresAt)]]);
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
  }
  await loadResources();
}

async function loadMembers() {
  const response = await apiFetch("/api/v1/organizations/" + workspace.orgId + "/members");
  workspace.members = {};
  if (response.ok) (await response.json()).forEach(m => { workspace.members[m.userId] = m.email || m.displayName; });
}

function renderQuotas(usage) {
  const line = document.getElementById("quota-line");
  line.hidden = usage.length === 0;
  line.replaceChildren(document.createTextNode("Organization quota: "));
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
    workspace.pollTimer = setTimeout(loadResources, 1500);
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
  if (workspace.types) return;
  const [types, providers] = await Promise.all([apiFetch("/api/v1/resource-types"), apiFetch("/api/v1/providers")]);
  workspace.types = types.ok ? await types.json() : [];
  workspace.providers = providers.ok ? await providers.json() : [];
  renderTypeOptions();
}

/** The create form offers only the types of the current page (all of them on the overview). */
function renderTypeOptions() {
  const select = document.getElementById("resource-type");
  const offered = (workspace.types || []).filter(t => inFilter(t.type));
  select.replaceChildren(...offered.map(t => {
    const provider = providerForType(t.type);
    return option(t.type, t.displayName + (provider && provider.simulated ? " (simulated)" : ""));
  }));
  renderTypeFields();
}

function renderTypeFields() {
  const container = document.getElementById("resource-fields");
  const type = (workspace.types || []).find(t => t.type === document.getElementById("resource-type").value);
  if (!type) {
    container.replaceChildren();
    return;
  }
  container.replaceChildren(...type.fields.map(f => {
    const wrap = document.createElement("div");
    wrap.className = "field";
    const id = "spec-" + f.name;
    const label = document.createElement("label");
    label.htmlFor = id;
    label.textContent = f.description;
    let input;
    if (f.kind === "CHOICE") {
      input = document.createElement("select");
      if (f.defaultValue == null) input.append(option("", "Choose…"));
      f.choices.forEach(c => input.append(option(c, c)));
      if (f.defaultValue != null) input.value = f.defaultValue;
    } else if (f.kind === "BOOLEAN") {
      wrap.className = "field check";
      input = document.createElement("input");
      input.type = "checkbox";
      input.checked = !!f.defaultValue;
    } else if (f.kind === "TEXT") {
      input = document.createElement("input");
      input.type = "text";
      input.maxLength = 100;
      input.autocomplete = "off";
      input.spellcheck = false;
      if (f.pattern) input.pattern = f.pattern.replace(/^\^/, "").replace(/\$$/, "");
      if (f.name === "network") input.setAttribute("list", "network-names");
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
    if (f.defaultValue == null) input.required = true;
    if (f.kind === "BOOLEAN") wrap.append(input, label); else wrap.append(label, input);
    return wrap;
  }));
}

function readSpec(form) {
  const spec = {};
  form.querySelectorAll("[name^='spec.']").forEach(input => {
    const key = input.name.slice(5);
    if (input.dataset.kind === "BOOLEAN") spec[key] = input.checked;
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
    fillMeta(meta, [i.organizationSlug, "role " + i.role, i.invitedBy ? "invited by " + i.invitedBy : null, ["expires ", timeNode(i.expiresAt)]]);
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
  if (response.ok && action === "accept") {
    workspace.orgId = (await response.json()).id;
    workspace.projectId = null;
    await loadSignedInView();
  } else {
    await loadMyInvitations();
  }
}

function bindWorkspace() {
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

function mutedItem(text) {
  const item = document.createElement("li");
  item.className = "muted";
  item.textContent = text;
  return item;
}


function stateChip(state) {
  const chip = document.createElement("span");
  chip.className = "state state-" + state;
  chip.textContent = state;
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
    fillMeta(meta, [a.role || "no role", a.description, ["created ", timeNode(a.createdAt)],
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
  }
  await loadApiKeys();
}

async function copySecret() {
  const value = document.getElementById("sa-secret-value").textContent;
  const copyButton = document.getElementById("sa-secret-copy");
  try {
    await navigator.clipboard.writeText(value);
    copyButton.textContent = "Copied";
  } catch (error) {
    // Clipboard blocked: select the text so the user can copy it by hand.
    window.getSelection().selectAllChildren(document.getElementById("sa-secret-value"));
    copyButton.textContent = "Selected: copy it by hand";
  }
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
    form.reset();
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

const PAGES = ["overview", "iam", "compute", "storage", "network", "monitoring", "settings"];
const PAGE_TITLES = {
  overview: "Platform overview", iam: "Identity & Access", compute: "Compute", storage: "Object Storage",
  network: "Networking", monitoring: "Monitoring", settings: "Settings"
};
const NETWORK_TYPES = ["network.vpc", "network.subnet", "network.firewall-rule", "network.public-ip"];
const WORKSPACE_VIEWS = {
  overview: [null, "Projects & resources", "Choose an organization and a project, then create resources in it."],
  compute: [["compute.vm"], "Instances", "Virtual machines of the selected project: create, start, stop, restart and delete them."],
  network: [NETWORK_TYPES, "Networks, subnets, firewall rules and public IPs", "Networking resources of the selected project. A subnet, rule or IP needs an ACTIVE network first."],
  storage: [["storage.bucket"], "Buckets", "Create and delete buckets of the selected project. Who may read and write is fixed when a bucket is created."]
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
  "iam-policies", "iam-audit", "monitoring-section", "settings-section", "iam-admin-note"];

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
  }
  hidePageSections();
  try {
    if (!currentOrg() && ["storage", "compute"].includes(route.page)) return;
    if (route.key === "storage") await loadStorage();
    else if (route.key === "storage/bucket" && route.id) await loadBucket(route.id);
    else if (route.key === "compute/instance" && route.id) await loadInstance(route.id);
    else if (route.page === "iam") await loadIam(route);
    else if (route.page === "monitoring") await loadMonitoring();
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
  td.append(text == null ? "–" : text instanceof Node ? text : String(text));
  if (className) td.className = className;
  return td;
}

function row(...cells) {
  const tr = document.createElement("tr");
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
  hour: "2-digit", minute: "2-digit", second: "2-digit", timeZoneName: "short" });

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
    line.textContent = "Organization storage: " + formatBytes(u.usedBytes) + " of " + formatBytes(u.limitBytes)
      + " in " + u.objectCount + " object" + (u.objectCount === 1 ? "" : "s") + " · at most " + formatBytes(u.maxObjectBytes)
      + " per object · backend: " + u.backend + (u.persistent ? " (persistent)" : " (not persistent)");
    line.classList.toggle("full", u.usedBytes >= u.limitBytes);
  } else {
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
    title.textContent = b.name;
    const meta = document.createElement("span");
    meta.className = "slug";
    meta.textContent = b.objectCount + " object" + (b.objectCount === 1 ? "" : "s") + " · " + formatBytes(b.sizeBytes)
      + " · read: " + b.readRole + "+ · write: " + b.writeRole + "+";
    name.append(title, meta);
    item.append(name, stateChip(b.state));
    if (b.state === "ACTIVE") item.append(routeLink("Open", "#/storage/bucket/" + b.id, "Open bucket " + b.name));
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
    document.getElementById("object-list").replaceChildren();
    return;
  }
  const bucket = await response.json();
  storage.bucket = bucket;
  setText("bucket-title", bucket.name);
  setText("bucket-meta", bucket.objectCount + " object" + (bucket.objectCount === 1 ? "" : "s") + " · "
    + formatBytes(bucket.sizeBytes) + " · read: " + bucket.readRole + "+ · write: " + bucket.writeRole + "+");
  const canUpload = roleAtLeast(bucket.writeRole) && bucket.state === "ACTIVE";
  document.getElementById("upload-form").hidden = !canUpload;
  if (!storage.usage) {
    const usage = await apiFetch(orgPath() + "/storage/usage");
    storage.usage = usage.ok ? await usage.json() : null;
  }
  setText("upload-limit", storage.usage ? "At most " + formatBytes(storage.usage.maxObjectBytes) + " per object." : "");
  await loadObjects();
}

async function loadObjects() {
  const bucket = storage.bucket;
  const list = document.getElementById("object-list");
  if (!bucket) return;
  if (!roleAtLeast(bucket.readRole)) {
    list.replaceChildren(mutedItem("Your role cannot list this bucket's objects (it needs " + bucket.readRole + " or higher)."));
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
    list.replaceChildren(mutedItem(storage.prefix ? "No objects start with that prefix." : "This bucket is empty."));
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
    fillMeta(meta, [formatBytes(o.sizeBytes), o.contentType, ["updated ", timeNode(o.updatedAt)], "sha256 " + o.sha256.slice(0, 12) + "…"]);
    name.append(title, meta);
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
  if (!response.ok) document.getElementById("object-error").textContent = await problemText(response);
  await loadBucket(storage.bucket.id);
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
  document.getElementById("link-copy").addEventListener("click", async () => {
    const value = document.getElementById("link-value").textContent;
    try {
      await navigator.clipboard.writeText(value);
      document.getElementById("link-copy").textContent = "Copied";
    } catch (error) {
      window.getSelection().selectAllChildren(document.getElementById("link-value"));
      document.getElementById("link-copy").textContent = "Selected: copy it by hand";
    }
  });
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
    setText("instance-title", "Instance");
    setText("instance-meta", await problemText(response));
    facts.replaceChildren();
    actions.replaceChildren();
    document.getElementById("instance-ops").replaceChildren();
    return;
  }
  const r = await response.json();
  setText("instance-title", r.name);
  document.getElementById("instance-meta").replaceChildren("Created ", timeNode(r.createdAt), " by " + memberLabel(r.createdBy));
  document.getElementById("instance-sim").hidden = !r.simulated;
  facts.replaceChildren(kv("State", r.state), kv("Power", r.powerState), kv("Provider", r.provider + (r.simulated ? " (simulated)" : "")),
    kv("Image", r.spec.image), kv("vCPUs", r.spec.vcpus), kv("Memory", r.spec.memoryGb + " GiB"), kv("Boot disk", r.spec.diskGb + " GiB"),
    kv("Provider id", r.providerResourceId), kv("Last error", r.failureReason));
  const reload = () => loadInstance(resourceId);
  const buttons = [];
  if (canWrite() && !r.activeOperation && r.state === "ACTIVE") buttons.push(...powerActions(r, reload));
  if (canWrite() && !r.activeOperation && (r.state === "ACTIVE" || r.state === "FAILED")) {
    const remove = button("Delete", async () => {
      if (!window.confirm("Delete " + r.name + "? This cannot be undone.")) return;
      const del = await apiFetch(resourcesPath() + "/" + r.id, { method: "DELETE" });
      if (!del.ok) {
        document.getElementById("instance-error").textContent = await problemText(del);
        return;
      }
      window.location.hash = "#/compute";
    }, true);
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
      title.textContent = o.kind;
      const meta = document.createElement("span");
      meta.className = "slug";
      fillMeta(meta, [[timeNode(o.createdAt)], "attempts " + o.attempts, o.lastError]);
      name.append(title, meta);
      item.append(name, stateChip(o.state));
      return item;
    }));
  }
  if (r.activeOperation && parseRoute().id === resourceId) {
    setTimeout(() => { if (parseRoute().id === resourceId) loadInstance(resourceId); }, 1500);
  }
}

/* ---------- Identity & Access ---------- */

async function loadIam(route) {
  if (!currentOrg() && route.key !== "iam/roles") return;
  const admin = roleAtLeast("ADMIN");
  if (route.key === "iam") {
    document.getElementById("iam-overview").hidden = false;
    setText("iam-role", myRole());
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
    meta.textContent = [m.email, m.userId].filter(Boolean).join(" · ");
    name.append(title, meta);
    item.append(name);
    const self = workspace.me && m.userId === workspace.me.id;
    const ownerOnly = m.role === "OWNER" && myRole() !== "OWNER";
    if (admin && !self && !ownerOnly) {
      const select = document.createElement("select");
      select.className = "inline-select";
      select.setAttribute("aria-label", "Role of " + (m.email || m.userId));
      ["VIEWER", "MEMBER", "ADMIN", "OWNER"].forEach(role => {
        if (role === "OWNER" && myRole() !== "OWNER") return;
        select.append(option(role, role));
      });
      select.value = m.role;
      select.addEventListener("change", () => setMemberRole(m.userId, select.value, m.role));
      const label = m.email || m.displayName || m.userId;
      const remove = button("Remove", () => removeMember(m.userId, label), true);
      remove.setAttribute("aria-label", "Remove " + label);
      const actions = document.createElement("span");
      actions.className = "actions";
      actions.append(select, remove);
      item.append(actions);
    } else {
      const role = document.createElement("span");
      role.className = "role";
      role.textContent = m.role;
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
    list.replaceChildren(mutedItem("No invitations yet."));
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
    fillMeta(meta, ["role " + i.role, ["invited ", timeNode(i.createdAt)],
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
  setText("invite-error", response.ok ? "" : await problemText(response));
  await loadInvitations();
}

async function setMemberRole(userId, role, previous) {
  const errorBox = document.getElementById("member-form-error");
  errorBox.textContent = "";
  if (role !== previous && !window.confirm("Change this member's role from " + previous + " to " + role + "?")) {
    await loadMembersPage();
    return;
  }
  const response = await apiFetch(orgPath() + "/members/" + encodeURIComponent(userId), {
    method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ role })
  });
  if (!response.ok) errorBox.textContent = await problemText(response);
  await loadMembersPage();
}

async function removeMember(userId, label) {
  if (!window.confirm("Remove " + label + " from this organization? They lose access at once.")) return;
  const response = await apiFetch(orgPath() + "/members/" + encodeURIComponent(userId), { method: "DELETE" });
  document.getElementById("member-form-error").textContent = response.ok ? "" : await problemText(response);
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
  await loadMembersPage();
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
    title.textContent = r.role;
    const meta = document.createElement("span");
    meta.className = "slug";
    meta.textContent = r.description;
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
  document.querySelector("#permission-table tbody").replaceChildren(...model.permissions.map(p => row(
    cell(p.action, "mono"), cell(p.service), cell(p.minimumRole),
    cell([p.description, p.peopleOnly ? "people only, not service accounts" : null,
      p.scope === "BUCKET" ? "also the bucket's own rule" : null].filter(Boolean).join(" · ")))));
}

async function loadPolicyPage() {
  document.getElementById("iam-policies").hidden = false;
  const response = await apiFetch(orgPath() + "/policy");
  const summary = document.getElementById("policy-summary");
  const form = document.getElementById("policy-form");
  if (!response.ok) {
    summary.textContent = await problemText(response);
    form.hidden = true;
    return;
  }
  const view = await response.json();
  summary.replaceChildren(...(view.isDefault ? ["The default policy applies: every type is allowed and nothing needs an approval."]
    : ["Custom policy, last changed ", timeNode(view.updatedAt), " by " + memberLabel(view.updatedBy) + "."]),
    roleAtLeast("ADMIN") ? "" : " Only admins can change it.");
  form.hidden = !roleAtLeast("ADMIN");
  const compact = Object.fromEntries(Object.entries(view.policy || {}).filter(([, v]) => v !== null));
  document.getElementById("policy-json").value = JSON.stringify(compact, null, 2);
}

async function savePolicy(event) {
  event.preventDefault();
  const errorBox = document.getElementById("policy-error");
  errorBox.textContent = "";
  let body;
  try {
    body = JSON.parse(document.getElementById("policy-json").value || "{}");
  } catch (error) {
    errorBox.textContent = "This is not valid JSON.";
    return;
  }
  if (!window.confirm("Replace the organization's provisioning policy?")) return;
  const response = await apiFetch(orgPath() + "/policy", {
    method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body)
  });
  if (!response.ok) {
    errorBox.textContent = await problemText(response);
    return;
  }
  await loadPolicyPage();
}

async function loadAudit() {
  document.getElementById("iam-audit").hidden = false;
  const errorBox = document.getElementById("audit-error");
  errorBox.textContent = "";
  const response = await apiFetch(orgPath() + "/audit-events?limit=100");
  const body = document.querySelector("#audit-table tbody");
  if (!response.ok) {
    body.replaceChildren();
    errorBox.textContent = await problemText(response);
    return;
  }
  const events = await response.json();
  body.replaceChildren(...events.map(e => row(cell(timeNode(e.occurredAt)), cell(e.actorUserId ? memberLabel(e.actorUserId) : "system"),
    cell(e.action, "mono"), cell([e.targetType, e.targetId].filter(Boolean).join(" ")),
    cell(e.outcome + (e.detail ? ": " + e.detail : ""), e.outcome === "DENIED" ? "denied" : null))));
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
  const health = document.querySelector("#health-table tbody");
  if (!response.ok) {
    health.replaceChildren(row(cell(await problemText(response))));
    return;
  }
  const m = await response.json();
  renderNavStatuses(m.services);
  health.replaceChildren(...m.services.map(s => {
    const status = document.createElement("td");
    status.append(statusPill(s.status));
    if (s.simulated) {
      const sim = document.createElement("span");
      sim.className = "sim";
      sim.textContent = "Simulated";
      status.append(" ", sim);
    }
    const checks = document.createElement("td");
    checks.append(checkList(s.checks));
    const name = document.createElement("td");
    const link = document.createElement("a");
    link.href = SERVICE_ROUTES[s.id] || "#/";
    link.textContent = s.name;
    name.append(link);
    return row(name, status, checks);
  }));
  const h = m.http;
  document.getElementById("http-stats").replaceChildren(
    statTile("API requests", h ? h.requests : null),
    statTile("Server error rate", h && h.serverErrorRate != null ? (h.serverErrorRate * 100).toFixed(2) + " %" : null),
    statTile("Client errors (4xx)", h ? h.clientErrors : null),
    statTile("Mean latency", h ? formatMs(h.meanMs) : null),
    statTile("Max latency (recent)", h ? formatMs(h.maxMs) : null));
  document.querySelector("#endpoint-table tbody").replaceChildren(...(m.endpoints || []).map(e => row(
    cell(e.method + " " + e.uri, "mono"), cell(e.requests), cell(e.serverErrors), cell(formatMs(e.meanMs)), cell(formatMs(e.maxMs)))));
  const r = m.resources || {};
  const o = m.operations || {};
  document.getElementById("runtime-stats").replaceChildren(
    statTile("Uptime", r.uptimeSeconds != null ? Math.floor(r.uptimeSeconds / 3600) + " h " + Math.floor((r.uptimeSeconds % 3600) / 60) + " min" : null),
    statTile("DB connections", r.databaseConnectionsActive != null ? r.databaseConnectionsActive + " / " + r.databaseConnectionsMax : null),
    statTile("Heap in use", r.heapUsedBytes != null ? formatBytes(r.heapUsedBytes) : null),
    statTile("Operations queued", o.pending),
    statTile("Operations running", o.running),
    statTile("Provider retries", o.retries));
}

/* ---------- Settings ---------- */

async function loadSettings() {
  document.getElementById("settings-section").hidden = false;
  const me = workspace.me || {};
  const config = auth.config || {};
  document.getElementById("settings-facts").replaceChildren(
    kv("Signed in as", me.email || me.displayName),
    kv("Your user id", me.id),
    kv("Identity provider", config.issuer),
    kv("Console client", config.clientId),
    kv("Times are shown in", Intl.DateTimeFormat().resolvedOptions().timeZone + " (from this browser)"),
    kv("Organization", currentOrg() ? currentOrg().name + " (" + currentOrg().role + ")" : null));
  const copy = button("Copy id", copyUserId);
  copy.className = "btn btn-secondary";
  document.querySelectorAll("#settings-facts dd")[1].append(" ", copy);
  const list = document.getElementById("settings-quotas");
  if (!currentOrg()) {
    list.replaceChildren(mutedItem("Create or join an organization first."));
    return;
  }
  const [quotas, usage] = await Promise.all([apiFetch(orgPath() + "/quotas"), apiFetch(orgPath() + "/storage/usage")]);
  const items = [];
  if (quotas.ok) {
    (await quotas.json()).forEach(q => {
      const item = document.createElement("li");
      const name = document.createElement("span");
      name.className = "org-name";
      const title = document.createElement("span");
      title.textContent = q.description;
      const meta = document.createElement("span");
      meta.className = "slug";
      meta.textContent = q.used + " of " + q.limit + " used";
      name.append(title, meta);
      item.append(name);
      items.push(item);
    });
  }
  if (usage.ok) {
    const u = await usage.json();
    const item = document.createElement("li");
    const name = document.createElement("span");
    name.className = "org-name";
    const title = document.createElement("span");
    title.textContent = "Object storage";
    const meta = document.createElement("span");
    meta.className = "slug";
    meta.textContent = formatBytes(u.usedBytes) + " of " + formatBytes(u.limitBytes) + " used · at most " + formatBytes(u.maxObjectBytes) + " per object";
    name.append(title, meta);
    item.append(name);
    items.push(item);
  }
  list.replaceChildren(...(items.length ? items : [mutedItem("Limits could not be loaded.")]));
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
  document.getElementById("policy-form").addEventListener("submit", savePolicy);
  document.getElementById("audit-export").addEventListener("click", exportAudit);
  document.getElementById("monitoring-refresh").addEventListener("click", loadMonitoring);
}

bindPages();
applyRoute();

initAuth();
