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

function serviceCard(service) {
  const live = service.status !== "planned";
  const card = document.createElement("article");
  card.className = "card service-card" + (live ? " is-live" : "");
  const top = document.createElement("div");
  top.className = "service-top";
  const badge = document.createElement("span");
  badge.className = "service-icon";
  badge.append(icon(SERVICE_ICONS[service.id] || "i-overview"));
  const title = document.createElement("h3");
  title.textContent = service.name;
  const status = document.createElement("span");
  status.className = "pill status" + (live ? " pill-accent" : "");
  status.textContent = service.status;
  top.append(badge, status);
  const body = document.createElement("div");
  body.className = "service-body";
  const detail = document.createElement("p");
  detail.textContent = live ? "Foundation endpoint available" : "Not enabled in this release";
  body.append(title, detail);
  card.append(top, body);
  return card;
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
    const available = services.filter(service => service.status !== "planned").length;
    setText("stat-total", String(services.length));
    setText("stat-available", String(available));
    setText("stat-planned", String(services.length - available));
    if (data.release) setText("release", data.release);
    if (data.environment) setText("environment", data.environment.replace(/-/g, " "));
    updated.textContent = "Updated " + new Date(data.generatedAt).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit" });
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
  sessionStorage.setItem(PKCE_KEY, JSON.stringify({ verifier, state, nonce, silent: Boolean(silent) }));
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
  window.history.replaceState({}, document.title, "/");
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
  sessionStorage.removeItem(SIGNED_IN_KEY);
  document.getElementById("org-section").hidden = true;
  document.getElementById("workspace-section").hidden = true;
  clearTimeout(workspace.pollTimer);
  resetServiceAccounts();
  renderAccount(null);
  showAuthError(message);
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
    return item;
  }));
}

/* ---------- Projects & resources ---------- */

const ROLE_RANK = { VIEWER: 0, MEMBER: 1, ADMIN: 2, OWNER: 3 };
const workspace = { organizations: [], orgId: null, projectId: null, types: null, providers: null, pollTimer: null, me: null, members: {} };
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

function renderResources(resources) {
  const list = document.getElementById("resource-list");
  document.getElementById("simulated-note").hidden = !resources.some(r => r.simulated)
    && !(workspace.providers || []).some(p => p.simulated);
  if (resources.length === 0) {
    const empty = document.createElement("li");
    empty.className = "muted";
    empty.textContent = "No resources in this project yet.";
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
    meta.textContent = (type ? type.displayName : r.type) + " · " + specSummary(r.spec) + progress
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
    } else if (canWrite() && !op && (r.state === "ACTIVE" || r.state === "FAILED")) {
      const remove = button("Delete", () => deleteResource(r), true);
      remove.setAttribute("aria-label", "Delete " + r.name);
      item.append(remove);
    }
    return item;
  }));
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
    meta.textContent = a.resourceType + " · " + specSummary(a.spec) + " · " + a.reasons.join("; ")
      + " · expires " + new Date(a.expiresAt).toLocaleString();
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
  document.getElementById("resource-form").hidden = !canWrite() || (workspace.types || []).length === 0;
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
  if (resources.some(r => IN_FLIGHT.includes(r.state) || r.activeOperation)) {
    workspace.pollTimer = setTimeout(loadResources, 1500);
  }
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
  const select = document.getElementById("resource-type");
  select.replaceChildren(...workspace.types.map(t => option(t.type, t.displayName)));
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

function bindWorkspace() {
  document.getElementById("ws-org").addEventListener("change", event => {
    workspace.orgId = event.target.value;
    workspace.projectId = null;
    loadProjects();
    loadServiceAccounts();
  });
  document.getElementById("ws-project").addEventListener("change", event => {
    workspace.projectId = event.target.value;
    loadResources();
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

function shortDate(value) {
  return value ? new Date(value).toLocaleDateString([], { year: "numeric", month: "short", day: "numeric" }) : "";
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
    meta.textContent = [a.role || "no role", a.description, "created " + shortDate(a.createdAt),
      a.disabledAt ? "disabled " + shortDate(a.disabledAt) : null].filter(Boolean).join(" · ");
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
    meta.textContent = ["created " + shortDate(k.createdAt),
      (k.state === "EXPIRED" ? "expired " : "expires ") + shortDate(k.expiresAt),
      k.lastUsedAt ? "last used " + shortDate(k.lastUsedAt) : "never used",
      k.revokedAt ? "revoked " + shortDate(k.revokedAt) : null].filter(Boolean).join(" · ");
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

async function loadSignedInView() {
  const response = await apiFetch("/api/v1/me");
  if (!response.ok) throw new Error("Could not load your account (" + response.status + ")");
  const me = await response.json();
  workspace.me = me;
  renderAccount(me);
  renderOrganizations(me.organizations);
  document.getElementById("org-section").hidden = false;
  await renderWorkspace(me.organizations);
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
    }
  } catch (error) {
    console.error(error);
    signedOutLocally("Sign-in failed. Please try again.");
  }
}

initAuth();
