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

/* ---------- Changing the page in place: untouched parts stay as they are, so nothing flickers or loses the focus ---------- */

const MOTION = window.matchMedia("(prefers-reduced-motion: no-preference)");

/** What a node looks like, without what the person did to it (an opened "Details"). */
function looks(node) {
  return (node.outerHTML || node.textContent).replace(/ open=""/g, "");
}

function childrenOf(element) {
  return [...element.childNodes].filter(n => !(n.classList && n.classList.contains("leaving")));
}

/** Like replaceChildren, but does nothing when the new content is what is already there. */
function update(element, ...nodes) {
  const next = nodes.map(n => n instanceof Node ? n : document.createTextNode(n));
  element.removeAttribute("aria-busy");
  const old = childrenOf(element);
  if (old.length === next.length && old.every((n, i) => looks(n) === looks(next[i]))) return;
  keepFocus(element, () => element.replaceChildren(...next));
}

/** Runs a change and puts the focus back on the same control when the change replaced it. */
function keepFocus(element, change) {
  const active = document.activeElement;
  const name = active && element.contains(active) ? active.getAttribute("aria-label") || active.textContent : null;
  change();
  if (name === null || (document.activeElement === active && !active.closest("[inert]"))) return;
  const same = [...element.querySelectorAll("button, a, select, input, summary")]
    .find(e => !e.closest("[inert]") && (e.getAttribute("aria-label") || e.textContent) === name);
  if (same) same.focus({ preventScroll: true });
  else {
    element.tabIndex = -1; // the control is gone (its row was deleted): stay in the list instead of jumping to the top
    element.focus({ preventScroll: true });
  }
}

/**
 * Shows a list. Rows are recognized by their key: a row that did not change stays, a new one fades in, a changed one is
 * marked for a moment and a removed one fades out. The first fill of a list is not animated row by row.
 */
function syncList(list, items, keyOf, build, emptyText) {
  const first = !list.dataset.filled;
  list.dataset.filled = "1";
  list.removeAttribute("aria-busy");
  const old = new Map();
  childrenOf(list).forEach(n => { if (n.rowKey === undefined) n.remove(); else old.set(n.rowKey, n); });
  if (items.length === 0) {
    items = [null];
    build = () => mutedItem(emptyText);
    keyOf = () => "empty";
  }
  const rows = items.map(item => {
    const key = keyOf(item);
    const data = JSON.stringify(item);
    const row = build(item);
    row.shown = row.cloneNode(true);
    const before = old.get(key);
    old.delete(key);
    if (before) {
      const same = looks(before.shown) === looks(row.shown);
      if (same && before.rowData === data) return before;
      if (!same && stateShown(before) !== stateShown(row)) flash(row, "changed");
    } else if (!first && item) {
      flash(row, "entering");
    }
    row.rowKey = key;
    row.rowData = data;
    return row;
  });
  keepFocus(list, () => {
    old.forEach(row => leave(row, first || row.rowKey === "empty"));
    rows.forEach((row, i) => {
      const at = childrenOf(list)[i];
      if (at === row) return;
      const replaced = at && at.rowKey === row.rowKey;
      list.insertBefore(row, at || null);
      if (replaced) at.remove();
    });
    childrenOf(list).slice(rows.length).forEach(n => n.remove());
  });
}

function stateShown(row) {
  const chip = row.querySelector(".state, .role");
  return chip ? chip.textContent : "";
}

function flash(element, name) {
  if (!MOTION.matches) return;
  element.classList.add(name);
  setTimeout(() => element.classList.remove(name), 1300); // after the longest of its animations
}

/** Removes a row after it faded out; it is out of reach from the start. */
function leave(row, atOnce) {
  if (atOnce || !MOTION.matches) {
    row.remove();
    return;
  }
  row.classList.add("leaving");
  row.setAttribute("aria-hidden", "true");
  row.inert = true;
  setTimeout(() => row.remove(), 170);
}

/** Back to the loading placeholder, for data of another person, organization or project. */
function forget(element) {
  element.replaceChildren();
  delete element.dataset.filled;
  element.setAttribute("aria-busy", "true");
}

let answerQuestion = null;

/** Asks before something that cannot be taken back. Resolves to false or true, or to the text when one is asked for. */
function ask({ title, text = "", action, danger = true, field = null }) {
  const dialog = document.getElementById("confirm-dialog");
  const input = document.getElementById("confirm-input");
  if (answerQuestion) answerQuestion(false);
  setText("confirm-title", title);
  setText("confirm-text", text);
  document.getElementById("confirm-text").hidden = !text;
  document.getElementById("confirm-field").hidden = !field;
  setText("confirm-label", field || "");
  input.value = "";
  input.required = !!field;
  const ok = document.getElementById("confirm-ok");
  ok.textContent = action;
  ok.className = "btn " + (danger ? "btn-danger" : "btn-primary");
  dialog.showModal();
  (field ? input : danger ? document.getElementById("confirm-cancel") : ok).focus();
  return new Promise(resolve => {
    answerQuestion = answer => {
      answerQuestion = null;
      if (dialog.open) dialog.close();
      resolve(answer && field ? input.value.trim() || false : answer);
    };
  });
}
document.getElementById("confirm-form").addEventListener("submit", event => {
  event.preventDefault();
  if (answerQuestion) answerQuestion(true);
});
document.getElementById("confirm-cancel").addEventListener("click", () => { if (answerQuestion) answerQuestion(false); });
document.getElementById("confirm-dialog").addEventListener("close", () => { if (answerQuestion) answerQuestion(false); });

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

const overview = { at: 0, timer: null };

/** The public status of the platform. Asked again when the page is opened later, and soon while a service has trouble. */
async function loadOverview() {
  clearTimeout(overview.timer);
  overview.at = Date.now();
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
      update(target, empty);
    } else {
      update(target, ...services.map(serviceCard));
    }
    renderNavStatuses(services);
    rememberSetupHint(services);
    const simulated = services.filter(service => service.simulated).map(service => service.name);
    if (simulated.length) {
      setText("hero-text", "Organize people and projects, store files, and try out virtual machines and networks. "
        + simulated.join(" and ") + (simulated.length > 1 ? " are" : " is") + " simulated: nothing real runs there.");
    }
    const available = services.filter(service => service.status === "operational").length;
    setText("services-summary", available + " of " + services.length + " operational, from live checks made by the server");
    if (data.release) setText("release", data.release);
    if (data.environment) {
      setText("environment", data.environment.replace(/-/g, " "));
      document.getElementById("environment-badge").hidden = false;
    }
    updated.textContent = "Updated " + new Date(data.generatedAt).toLocaleTimeString([], { hour: "2-digit", minute: "2-digit", timeZoneName: "short" });
    updated.title = utcText(data.generatedAt);
    if (services.some(service => ["degraded", "unavailable"].includes(service.status))) overview.timer = setTimeout(loadOverview, 15000);
  } catch (error) {
    const empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "The platform status could not be loaded. The server may still be starting: reload this page in a minute.";
    update(target, empty);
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

// ---------------------------------------------------------------------------------------------
// Sign-in: OpenID Connect authorization code flow with PKCE (S256) against the ASAA Cloud realm.
// Tokens live only in this page's memory (never localStorage/sessionStorage). sessionStorage holds
// only the one-time PKCE verifier/state/nonce (with the public sign-in settings) during the redirect, a "was
// signed in" flag, so a reload can silently resume the identity provider session (prompt=none) without a
// password, and the ids of the chosen organization and project. Nothing the API answered is ever stored.
// ---------------------------------------------------------------------------------------------
const PKCE_KEY = "asaa.cloud.pkce";
const SIGNED_IN_KEY = "asaa.cloud.signedIn";
const PLACE_KEY = "asaa.cloud.place";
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
  sessionStorage.setItem(PKCE_KEY, JSON.stringify({ verifier, state, nonce, silent: Boolean(silent), hash: window.location.hash, config: auth.config }));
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
    sessionStorage.removeItem(PLACE_KEY); // whoever signs in next in this tab may be somebody else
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
  const { quiet, ...request } = options;
  if (!quiet) busy(1);
  try {
    const response = await fetch(path, {
      ...request,
      headers: { ...(request.headers || {}), Authorization: "Bearer " + auth.accessToken, Accept: "application/json" }
    });
    if (response.status === 401 && !retried && auth.refreshToken) {
      await refreshTokens();
      return await apiFetch(path, options, true);
    }
    return response;
  } finally {
    if (!quiet) busy(-1);
    if (request.method && request.method !== "GET") clearAnswers();
  }
}

/* A thin bar under the header while requests take noticeably long; background refreshes do not show it. */
const waiting = { count: 0, timer: null };

function busy(change) {
  waiting.count += change;
  const bar = document.getElementById("progress");
  clearTimeout(waiting.timer);
  waiting.timer = setTimeout(() => { bar.hidden = waiting.count === 0; }, waiting.count ? 250 : 80);
}

/* ---------- Answers of the API, remembered in this page's memory only ----------
 * A page that was open before shows its last content at once and is refreshed behind it; the same question asked twice at
 * a time is sent once. Everything is dropped on sign-out, when another organization is chosen, and after every change. */
const answers = new Map();
let changes = 0;

function clearAnswers() {
  changes++;
  answers.clear();
}

/** The last answer to a question, or null; for showing something while it is asked again. */
function lastAnswer(path) {
  const known = answers.get(path);
  return known && known.answer && known.answer.ok ? known.answer : null;
}

/** GET as { ok, data } or { ok: false, problem }. An answer younger than maxAge (ms) is used again. */
function getJson(path, { maxAge = 0, quiet = false } = {}) {
  const known = answers.get(path);
  if (known && known.warmUntil > Date.now()) {
    known.warmUntil = 0;
    return known.running || Promise.resolve(known.answer);
  }
  if (known && (known.running || Date.now() - known.at < maxAge)) return known.running || Promise.resolve(known.answer);
  const entry = { at: 0, answer: known ? known.answer : null, running: null };
  const changesBefore = changes;
  entry.running = (async () => {
    try {
      const response = await apiFetch(path, { quiet });
      const answer = response.ok ? { ok: true, data: await response.json() } : { ok: false, status: response.status, problem: await problemText(response) };
      // Something was changed while this was on its way, so it may already be out of date: ask again.
      if (changes !== changesBefore && signedIn()) return await getJson(path, { quiet });
      entry.answer = answer;
      entry.at = answer.ok ? Date.now() : 0;
      return answer;
    } finally {
      entry.running = null;
      if (!entry.answer && answers.get(path) === entry) answers.delete(path);
    }
  })();
  answers.set(path, entry);
  return entry.running;
}

/** Asks for several things at once before they are needed; whoever needs one of them next gets this answer. */
function prefetch(paths) {
  paths.forEach(path => {
    getJson(path).catch(() => {}); // whoever needs it asks again and reports the problem
    if (answers.has(path)) answers.get(path).warmUntil = Date.now() + 10000;
  });
}

/** Shows the last answer at once, then asks again and shows the new one, unless the person has moved on meanwhile. */
async function show(path, render, options) {
  const orgAtStart = workspace.orgId;
  const route = currentRoute;
  const known = lastAnswer(path);
  if (known) render(known);
  const answer = await getJson(path, options);
  if (workspace.orgId !== orgAtStart || currentRoute !== route || !signedIn()) return null;
  const same = known && answer.ok && (answer === known || JSON.stringify(answer.data) === JSON.stringify(known.data));
  if (!same) render(answer);
  return answer;
}

/** The place the person works in, so a reload returns to it. Only ids and "is admin" are stored; sign-out removes them. */
function rememberPlace() {
  if (workspace.orgId) sessionStorage.setItem(PLACE_KEY, JSON.stringify({ orgId: workspace.orgId, projectId: workspace.projectId, admin: canAdmin() }));
}

function rememberedPlace() {
  return JSON.parse(sessionStorage.getItem(PLACE_KEY) || "null") || {};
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
  sessionStorage.removeItem(PLACE_KEY);
  Object.assign(workspace, { organizations: [], orgId: null, projectId: null, projects: [], me: null });
  document.getElementById("org-section").hidden = true;
  document.getElementById("workspace-section").hidden = true;
  document.getElementById("context-section").hidden = true;
  document.getElementById("my-invitations").hidden = true;
  forgetOrganization();
  ["my-invitation-list", "org-list", "ws-org", "ws-project"].forEach(id => forget(document.getElementById(id)));
  document.getElementById("settings-facts").replaceChildren();
  document.querySelectorAll("dialog[open]").forEach(dialog => dialog.close());
  renderAccount(null);
  showAuthError(message);
  applyRoute();
}

/** Drops everything the page knows and shows of an organization, before another one (or nobody) is shown. */
function forgetOrganization() {
  clearAnswers();
  clearTimeout(workspace.pollTimer);
  clearTimeout(workspace.instanceTimer);
  Object.assign(workspace, { resources: null, types: null, providers: null, catalogueOrg: null, members: {}, bucketFiles: {}, formPlace: null, instanceId: null });
  Object.assign(storage, { usage: null, bucket: null, shown: null, prefix: "" });
  resetServiceAccounts();
  closeShareLink();
  ["resource-list", "approval-list", "object-list", "member-list", "invitation-list", "sa-list", "sa-key-list", "instance-ops",
    "instance-facts", "instance-actions", "usage-stats", "settings-quotas", "storage-meter"].forEach(id => forget(document.getElementById(id)));
  ["audit-table", "usage-table"].forEach(id => forget(document.getElementById(id).tBodies[0]));
  ["network-names", "subnet-names"].forEach(id => document.getElementById(id).replaceChildren());
  ["quota-line", "storage-usage-line", "policy-summary", "iam-members", "iam-sa", "instance-title", "instance-meta", "bucket-title",
    "bucket-meta", "invite-done"].forEach(id => setText(id, ""));
  ["approval-area", "invitation-area", "policy-form", "policy-advanced", "policy-line", "simulated-note"]
    .forEach(id => { document.getElementById(id).hidden = true; });
  document.getElementById("policy-json").value = "";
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
  const enabled = !!auth.config && auth.config.authEnabled;
  document.getElementById("hero").hidden = !!me;
  document.getElementById("hero-signin").hidden = !enabled;
  if (!enabled) {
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
  const toggle = button((me.displayName || me.email || "?").trim().charAt(0), () => showAccountMenu(menu.hidden), true);
  toggle.id = "account-toggle";
  toggle.className = "avatar";
  toggle.title = label;
  toggle.setAttribute("aria-label", "Account menu of " + label);
  toggle.setAttribute("aria-expanded", "false");
  toggle.setAttribute("aria-controls", "account-menu");
  const menu = document.createElement("div");
  menu.id = "account-menu";
  menu.className = "card account-menu";
  menu.hidden = true;
  const who = document.createElement("span");
  who.className = "who";
  who.id = "signed-in-user";
  who.textContent = label;
  const settings = document.createElement("a");
  settings.href = "#/settings";
  settings.append(icon("i-settings"), "Settings");
  settings.addEventListener("click", () => showAccountMenu(false));
  menu.append(who, settings, button("Sign out", signOut, true));
  account.replaceChildren(toggle, menu);
}

function showAccountMenu(open) {
  const menu = document.getElementById("account-menu");
  if (!menu || menu.hidden === !open) return;
  menu.hidden = !open;
  document.getElementById("account-toggle").setAttribute("aria-expanded", String(open));
}
document.addEventListener("click", event => { if (!event.target.closest("#account")) showAccountMenu(false); });
document.addEventListener("keydown", event => {
  const menu = document.getElementById("account-menu");
  if (event.key !== "Escape" || !menu || menu.hidden) return;
  showAccountMenu(false);
  document.getElementById("account-toggle").focus();
});

/** A create form: open when there is nothing yet, otherwise behind its "New" button. */
function toggleForm(kind, open) {
  document.getElementById(kind + "-form").hidden = !open;
  document.getElementById(kind + "-new").setAttribute("aria-expanded", String(open));
}

function bindFormToggle(kind) {
  document.getElementById(kind + "-new").addEventListener("click", () => {
    const form = document.getElementById(kind + "-form");
    toggleForm(kind, form.hidden);
    if (!form.hidden) [...form.querySelectorAll("input, select")].find(e => e.checkVisibility()).focus();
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
  const section = document.getElementById("org-section");
  section.hidden = false;
  section.dataset.pages = organizations.length === 0 ? "overview settings" : "settings"; // on the overview only as the first step
  document.getElementById("org-new").hidden = organizations.length === 0;
  toggleForm("org", organizations.length === 0);
  syncList(document.getElementById("org-list"), organizations, org => org.id, org => {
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
  }, "Start here: create an organization below, then a project inside it. If someone invited you, their invitation appears at the top of this page.");
}

/* ---------- Projects & resources ---------- */

const ROLE_RANK = { VIEWER: 0, MEMBER: 1, ADMIN: 2, OWNER: 3 };
const workspace = { organizations: [], orgId: null, projectId: null, projects: [], types: null, providers: null, resources: null, bucketFiles: {},
  turn: 0, pollTimer: null, instanceTimer: null, me: null, members: {}, typeFilter: null, formPlace: null, setupHint: null };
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

/** Another organization: nothing of the previous one stays on the page or in memory. */
function selectOrganization(orgId, projectId) {
  if (workspace.orgId !== orgId) forgetOrganization();
  workspace.orgId = orgId;
  workspace.projectId = projectId || null;
}

async function renderWorkspace(organizations) {
  workspace.organizations = organizations;
  const none = organizations.length === 0;
  document.getElementById("workspace-section").hidden = none;
  document.getElementById("context-section").hidden = none;
  if (none) {
    if (workspace.orgId) selectOrganization(null);
    return;
  }
  if (!organizations.some(o => o.id === workspace.orgId)) selectOrganization(organizations[0].id);
  const select = document.getElementById("ws-org");
  update(select, ...organizations.map(o => option(o.id, o.name + " (" + plain(o.role) + ")")));
  select.value = workspace.orgId;
  prefetchPage(parseRoute());
  await loadProjects();
}

async function loadProjects(selectId) {
  const orgAtStart = workspace.orgId;
  const select = document.getElementById("ws-project");
  const answer = await getJson(projectsPath());
  if (workspace.orgId !== orgAtStart) return; // the user switched organization meanwhile
  if (!answer.ok) {
    update(select, option("", "Projects could not be loaded"));
    select.disabled = true;
    return;
  }
  const projects = answer.data;
  workspace.projects = projects;
  const none = projects.length === 0;
  document.getElementById("project-rename").hidden = none || !canWrite();
  document.getElementById("project-new").hidden = none || !canWrite();
  document.getElementById("no-project").hidden = !none || canWrite();
  toggleForm("project", none && canWrite());
  select.disabled = none;
  update(select, ...(none ? [option("", "No projects yet")] : projects.map(p => option(p.id, p.name + " · " + p.slug))));
  const keep = selectId || workspace.projectId;
  selectProject(none ? null : projects.some(p => p.id === keep) ? keep : projects[0].id);
  rememberPlace();
}

function selectProject(projectId) {
  if (workspace.projectId !== projectId) {
    Object.assign(workspace, { resources: null, bucketFiles: {}, formPlace: null });
    ["resource-list", "object-list"].forEach(id => forget(document.getElementById(id)));
  }
  workspace.projectId = projectId;
  document.getElementById("resource-area").hidden = !projectId;
  if (projectId) document.getElementById("ws-project").value = projectId;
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

/** How long until the next look: often right after a change, seldom when nothing can happen soon. 0: nothing to wait for. */
function refreshDelay(resources) {
  const operations = resources.map(r => r.activeOperation).filter(Boolean);
  const moving = resources.some(r => IN_FLIGHT.includes(r.state)) || operations.length > 0;
  if (!moving) return resources.some(r => r.pendingApproval) ? 20000 : 0;
  // Nothing changes for minutes while every running operation only waits for a free machine.
  if (document.hidden || (operations.length > 0 && operations.every(op => op.waitingForCapacity && op.state === "PENDING"))) return 20000;
  const since = Date.now() - (workspace.changedAt || 0);
  return since < 15000 ? 1200 : since < 60000 ? 2500 : 5000;
}

function renderResources(allResources) {
  workspace.resources = allResources;
  const resources = allResources.filter(r => inFilter(r.type));
  const names = type => allResources.filter(r => r.type === type && r.state === "ACTIVE").map(r => option(r.name, r.name));
  update(document.getElementById("network-names"), ...names("network.vpc"));
  update(document.getElementById("subnet-names"), ...names("network.subnet"));
  const offered = (workspace.types || []).filter(t => inFilter(t.type));
  const nextSimulated = offered.some(t => (providerForType(t.type) || {}).simulated);
  document.getElementById("simulated-note").hidden = !resources.some(r => r.simulated) && !nextSimulated;
  const setup = document.getElementById("simulated-setup");
  setup.hidden = !(canAdmin() && nextSimulated && workspace.setupHint);
  setText("simulated-hint", setup.hidden ? "" : workspace.setupHint);
  const mayCreate = canWrite() && offered.length > 0;
  document.getElementById("resource-new").hidden = !mayCreate;
  // The form is open where there is nothing yet; after that it is the person who opens and closes it.
  const place = workspace.projectId + " " + (workspace.typeFilter || "all");
  if (workspace.formPlace !== place || !mayCreate) toggleForm("resource", mayCreate && resources.length === 0);
  workspace.formPlace = place;
  syncList(document.getElementById("resource-list"), resources, r => r.id, resourceRow,
    (workspace.typeFilter ? "No resources of this kind in this project yet." : "No resources in this project yet.")
      + (canWrite() ? "" : " A member of this organization can create one."));
}

/**
 * Puts a resource the server just answered with into the list, without waiting for the next refresh. `path` is the
 * resourcesPath() the request was made for: returns false, and changes nothing, when another project is shown by now.
 */
function mergeResource(resource, path) {
  if (path !== resourcesPath()) return false;
  workspace.turn++; // an answer that is still on its way is older than this one
  workspace.changedAt = Date.now();
  const list = (workspace.resources || []).slice();
  const at = list.findIndex(r => r.id === resource.id);
  if (at >= 0) list.splice(at, 1, resource); else list.push(resource);
  renderResources(list.filter(r => r.state !== "DELETED"));
  return true;
}

function resourceRow(r) {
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
  item.dataset.state = shownState(r);
  let progress = approval ? " · waiting for approval: " + approval.reasons.join("; ") : "";
  if (op && op.waitingForCapacity) {
    progress = " · " + capacityWaitText(op);
  } else if (op) {
    progress = " · " + op.kind.toLowerCase() + " " + op.state.toLowerCase()
      + (op.attempts > 0 ? " (attempt " + op.attempts + " of " + op.maxAttempts + ")" : "")
      + (op.cancelRequested ? ", cancel requested" : "")
      + (op.lastError ? ": " + op.lastError : "");
  }
  const held = r.type === "storage.bucket" && r.state === "ACTIVE" ? workspace.bucketFiles[r.id] : null;
  // A page with one kind of resource does not repeat its name in every row.
  const kind = workspace.typeFilter && workspace.typeFilter.length === 1 ? "" : typeLabel(r.type) + " · ";
  meta.textContent = kind + (held ? files(held.objectCount) + " · " + formatBytes(held.sizeBytes) + " · " : "") + specSummary(r.type, r.spec)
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
  const make = (label, action, confirm) => {
    const b = button(label, async () => {
      const path = resourcesPath();
      if (confirm && !await ask({ title: label + " " + resource.name + "?", action: label, danger: false,
        text: resource.simulated ? "Simulated: only the recorded state changes." : "" })) return;
      const response = await apiFetch(path + "/" + resource.id + "/actions/" + action, { method: "POST" });
      setText(after ? "instance-error" : "resource-form-error", response.ok ? "" : await problemText(response));
      if (response.ok) {
        notify(label + " requested for " + resource.name + (resource.simulated ? " (simulated)." : "."));
        if (!mergeResource(await response.json(), path)) return;
      }
      await (after || (response.ok ? refreshAround : loadResources))();
    }, true);
    b.classList.add("neutral");
    b.setAttribute("aria-label", label + " " + resource.name);
    return b;
  };
  if (resource.powerState === "STOPPED") return [make("Start", "start", false)];
  return [make("Stop", "stop", true), make("Restart", "restart", true)];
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
  if (area.hidden) {
    forget(document.getElementById("approval-list"));
    return;
  }
  syncList(document.getElementById("approval-list"), pending, a => a.id, a => {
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
  }, "");
}

async function decideApproval(approval, action) {
  let body;
  if (action === "reject") {
    const reason = await ask({ title: "Reject this request?", field: "Reason (the requester will see it)", action: "Reject" });
    if (!reason) return;
    body = JSON.stringify({ comment: reason });
  } else if (action === "withdraw" && !await ask({ title: "Withdraw this approval request?", action: "Withdraw" })) {
    return;
  }
  const response = await apiFetch("/api/v1/organizations/" + workspace.orgId + "/approvals/" + approval.id + "/" + action, {
    method: "POST",
    headers: body ? { "Content-Type": "application/json" } : {},
    body
  });
  setText("resource-form-error", response.ok ? "" : await problemText(response));
  if (response.ok) {
    workspace.changedAt = Date.now();
    notify("Request " + { approve: "approved", reject: "rejected", withdraw: "withdrawn" }[action] + ".");
  }
  await loadResources();
}

/** Names for the user ids in other answers. */
async function loadMembers() {
  const orgAtStart = workspace.orgId;
  const answer = await getJson(orgPath() + "/members", { maxAge: 60000 });
  if (answer.ok && workspace.orgId === orgAtStart) {
    workspace.members = Object.fromEntries(answer.data.map(m => [m.userId, m.email || m.displayName]));
  }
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
  update(line, ...(usage.length ? ["Limits used: "] : []), ...usage.flatMap((u, i) => {
    const [label, unit] = QUOTA_LABELS[u.metric] || [u.metric, ""];
    const part = document.createElement("span");
    part.textContent = label + " " + u.used + "/" + u.limit + unit;
    if (u.remaining === 0) part.className = "full";
    part.title = u.description;
    return i > 0 ? [" · ", part] : [part];
  }));
}

/** The form names the one kind a page creates; the overview and networking offer several. */
function nameResourceForm() {
  const offered = (workspace.types || []).filter(t => inFilter(t.type));
  document.getElementById("resource-type-field").hidden = offered.length === 1;
  const single = offered.length === 1 ? offered[0].type : null;
  document.getElementById("resource-name").placeholder = single === "storage.bucket" ? "shared-files" : single ? "web-1" : "my-resource";
  const what = "New " + (single ? offered[0].displayName.toLowerCase() : "resource");
  setText("resource-form-title", what);
  setText("resource-new-label", what);
}

/** After a change that is already in the list: the limits, and the approvals or files when they are concerned. */
async function refreshAround(approvals) {
  if (approvals) return loadResources();
  const path = resourcesPath();
  pollLater();
  const quotas = await getJson(pageDataPaths().quotas, { quiet: true });
  if (quotas.ok && path === resourcesPath()) renderQuotas(quotas.data);
}

function pageDataPaths() {
  const org = orgPath();
  return { quotas: org + "/quotas", policy: org + "/policy", approvals: org + "/approvals?state=PENDING" };
}

/** Everything the resource list needs, asked for at once. What was shown before stays visible until the new answers are here. */
async function loadResources() {
  clearTimeout(workspace.pollTimer);
  document.getElementById("resource-area").hidden = !workspace.projectId;
  if (!workspace.projectId) return;
  const turn = ++workspace.turn;
  const path = resourcesPath();
  const paths = pageDataPaths();
  const known = lastAnswer(path);
  if (known && workspace.types) {
    renderResources(known.data);
    if (lastAnswer(paths.quotas)) renderQuotas(lastAnswer(paths.quotas).data);
  }
  const [resources, quotas, policy, approvals] = await Promise.all([getJson(path), getJson(paths.quotas, { maxAge: 30000 }),
    getJson(paths.policy, { maxAge: 30000 }), getJson(paths.approvals), loadCatalogue(),
    currentRoute && currentRoute.key === "storage" ? loadStorage() : null]);
  if (approvals.ok && approvals.data.length > 0) await loadMembers();
  if (turn !== workspace.turn || !workspace.projectId || path !== resourcesPath()) return; // something newer is shown
  if (!resources.ok) {
    syncList(document.getElementById("resource-list"), [], null, null, resources.problem);
    return;
  }
  renderResources(resources.data);
  if (quotas.ok) renderQuotas(quotas.data);
  if (policy.ok) renderPolicy(policy.data);
  if (approvals.ok) renderApprovals(approvals.data);
  pollLater();
}

/** Create and delete run in the background: look again until nothing is in flight. */
function pollLater() {
  clearTimeout(workspace.pollTimer);
  const delay = refreshDelay(workspace.resources || []);
  if (delay) workspace.pollTimer = setTimeout(pollResources, delay);
}

/** One request; the limits, approvals and files are only asked for again when something has finished. */
async function pollResources() {
  const path = resourcesPath();
  const turn = workspace.turn;
  const before = workspace.resources || [];
  let answer;
  try {
    answer = await getJson(path, { quiet: true });
  } catch (error) {
    if (turn === workspace.turn) workspace.pollTimer = setTimeout(pollResources, 10000);
    throw error; // reported once by the handler of unhandled rejections
  }
  if (turn !== workspace.turn || !answer.ok) return;
  showAuthError("");
  const settled = r => !IN_FLIGHT.includes(r.state) && !r.activeOperation && !r.pendingApproval;
  const finished = before.some(r => !settled(r) && !answer.data.some(n => n.id === r.id && !settled(n)));
  if (JSON.stringify(before) !== JSON.stringify(answer.data)) workspace.changedAt = Date.now();
  if (finished && currentRoute.key === "storage") await loadStorage(); // the new row comes with its number of files
  if (turn !== workspace.turn) return;
  renderResources(answer.data);
  if (finished) await refreshAround(before.some(r => r.pendingApproval));
  else pollLater();
}
document.addEventListener("visibilitychange", () => {
  if (!document.hidden && signedIn() && workspace.projectId && refreshDelay(workspace.resources || [])) pollResources();
});

async function cancelOperation(op) {
  const response = await apiFetch("/api/v1/organizations/" + workspace.orgId + "/operations/" + op.id + "/cancel", { method: "POST" });
  setText("resource-form-error", response.ok ? "" : await problemText(response));
  if (response.ok) workspace.changedAt = Date.now();
  await loadResources();
}

async function loadCatalogue() {
  // Which provider serves a type, and with which settings, can differ between organizations.
  if (workspace.types && workspace.catalogueOrg === workspace.orgId) return;
  const orgId = workspace.orgId;
  const base = "/api/v1/organizations/" + orgId;
  const [types, providers] = await Promise.all([getJson(base + "/resource-types"), getJson(base + "/providers")]);
  if (workspace.orgId !== orgId || (workspace.types && workspace.catalogueOrg === orgId)) return; // switched, or already filled in
  workspace.catalogueOrg = orgId;
  workspace.types = types.ok ? types.data : [];
  workspace.providers = providers.ok ? providers.data : [];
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
  const path = resourcesPath();
  submit.disabled = true;
  try {
    const response = await apiFetch(path, {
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
    if (path !== resourcesPath()) return; // another project is shown by now, perhaps with a form being filled in
    form.elements.namedItem("resourceName").value = "";
    toggleForm("resource", false);
    document.getElementById("resource-new").focus({ preventScroll: true });
    mergeResource(created, path);
    const row = document.querySelector("#resource-list [data-resource-id='" + created.id + "']");
    if (row) row.scrollIntoView({ block: "nearest", behavior: MOTION.matches ? "smooth" : "auto" });
    refreshAround(!!created.pendingApproval);
  } catch (error) {
    errorBox.textContent = "Network error: press Create resource again to retry safely.";
  } finally {
    submit.disabled = false;
  }
}

async function deleteResource(resource) {
  const path = resourcesPath();
  if (!await ask({ title: "Delete " + resource.name + "?", text: "This cannot be undone.", action: "Delete" })) return;
  const response = await apiFetch(path + "/" + resource.id, { method: "DELETE" });
  setText("resource-form-error", response.ok ? "" : await problemText(response));
  if (response.ok) {
    notify(resource.name + " is being deleted.");
    if (!mergeResource(await response.json(), path)) return;
    await refreshAround(!!resource.pendingApproval);
  } else {
    await loadResources();
  }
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
    await loadPage(currentRoute);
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
  const answer = await getJson("/api/v1/me/invitations", { maxAge: 15000 });
  const invitations = answer.ok ? answer.data : [];
  if (!signedIn()) return;
  document.getElementById("my-invitations").hidden = invitations.length === 0;
  syncList(document.getElementById("my-invitation-list"), invitations, i => i.id, i => {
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
  }, "No invitations.");
}

async function answerInvitation(invitation, action) {
  if (action === "decline" && !await ask({ title: "Decline the invitation to " + invitation.organizationName + "?", action: "Decline" })) return;
  const response = await apiFetch("/api/v1/me/invitations/" + invitation.id + "/" + action, { method: "POST" });
  setText("my-invitation-error", response.ok ? "" : await problemText(response));
  if (response.ok) notify(action === "accept" ? "You joined " + invitation.organizationName + "." : "Invitation declined.");
  if (response.ok && action === "accept") {
    selectOrganization((await response.json()).id);
    await loadSignedInView();
  } else {
    await loadMyInvitations();
  }
}

function bindWorkspace() {
  bindFormToggle("org");
  ["project", "resource", "sa", "invite", "member"].forEach(bindFormToggle);
  suggestSlug("org-name", "org-slug");
  suggestSlug("project-name", "project-slug");
  document.getElementById("rename-form").addEventListener("submit", submitRename);
  document.getElementById("rename-cancel").addEventListener("click", () => document.getElementById("rename-dialog").close());
  document.getElementById("project-rename").addEventListener("click", () => {
    const project = (workspace.projects || []).find(p => p.id === workspace.projectId);
    if (project) openRename("project", project, projectsPath() + "/" + project.id);
  });
  document.getElementById("ws-org").addEventListener("change", async event => {
    selectOrganization(event.target.value);
    prefetchPage(parseRoute());
    showSections(currentRoute);
    await loadProjects();
    await leaveDetails();
  });
  document.getElementById("ws-project").addEventListener("change", async event => {
    selectProject(event.target.value);
    rememberPlace();
    await leaveDetails();
  });
  document.getElementById("project-form").addEventListener("submit", createProject);
  document.getElementById("resource-form").addEventListener("submit", createResource);
  document.getElementById("resource-type").addEventListener("change", renderTypeFields);
  bindServiceAccounts();
}

/** Another project or organization is chosen: the page of one machine or bucket gives way to its list. */
async function leaveDetails() {
  if (currentRoute.id) window.location.hash = "#/" + currentRoute.page;
  else await loadPage(currentRoute);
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
  toggleForm("sa", false);
}

async function loadServiceAccounts() {
  const orgAtStart = workspace.orgId;
  if (!canAdmin()) {
    resetServiceAccounts();
    return;
  }
  setText("sa-org-name", currentOrg().name);
  await show(serviceAccountsPath(), answer => {
    if (!answer.ok) {
      syncList(document.getElementById("sa-list"), [], null, null, answer.problem);
      document.getElementById("sa-keys").hidden = true;
      return;
    }
    serviceAccounts.accounts = answer.data;
    if (!answer.data.some(a => a.id === serviceAccounts.accountId)) serviceAccounts.accountId = null;
    if (serviceAccounts.orgId !== orgAtStart) toggleForm("sa", answer.data.length === 0);
    serviceAccounts.orgId = orgAtStart;
    renderServiceAccounts();
  });
  if (workspace.orgId === orgAtStart) await loadApiKeys();
}

function renderServiceAccounts() {
  syncList(document.getElementById("sa-list"), serviceAccounts.accounts, a => a.id, a => {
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
  }, "No service accounts yet. Create one to use the CLI or an SDK.");
}

async function selectServiceAccount(accountId) {
  serviceAccounts.accountId = serviceAccounts.accountId === accountId ? null : accountId;
  document.getElementById("sa-key-form-error").textContent = "";
  forget(document.getElementById("sa-key-list"));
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
  const answer = await getJson(serviceAccountsPath() + "/" + account.id + "/keys");
  if (serviceAccounts.accountId !== account.id) return;
  syncList(list, answer.ok ? answer.data : [], k => k.id, k => {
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
  }, answer.ok ? (account.state === "ACTIVE" ? "No API keys yet." : "This account is disabled.") : answer.problem);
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
    toggleForm("sa", false);
    forget(document.getElementById("sa-key-list"));
    serviceAccounts.accountId = created.id;
    await loadServiceAccounts();
  } finally {
    submit.disabled = false;
  }
}

async function disableServiceAccount(account) {
  if (!await ask({ title: "Disable " + account.name + "?", text: "Its API keys stop working at once and it cannot be enabled again.", action: "Disable" })) return;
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
  if (!await ask({ title: "Revoke key " + key.name + " of " + account.name + "?", text: "Requests using it fail from now on.", action: "Revoke" })) return;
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
  const place = rememberedPlace();
  if (!workspace.orgId && place.orgId) {
    // Start asking for the last place's data together with the account; the server checks every request anyway.
    workspace.orgId = place.orgId;
    workspace.projectId = place.projectId;
    prefetchPage(parseRoute(), place.admin);
  }
  prefetch(["/api/v1/me/invitations"]);
  const response = await apiFetch("/api/v1/me");
  if (!response.ok) throw new Error("Could not load your account (" + response.status + ")");
  const me = await syncProfile(await response.json());
  resuming = false;
  workspace.me = me;
  renderAccount(me);
  renderOrganizations(me.organizations);
  loadMyInvitations();
  await renderWorkspace(me.organizations);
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
    selectOrganization(created.id); // continue in the new organization, with its first project
    notify("Organization " + created.name + " created.");
    await loadSignedInView();
    if (currentRoute.page === "settings") window.location.hash = "#/";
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
  const pending = JSON.parse(sessionStorage.getItem(PKCE_KEY) || "null");
  const answered = new URLSearchParams(window.location.search).has("state");
  // The settings of this same sign-in are at hand when the provider sends the person back.
  const config = answered && pending && pending.config ? pending.config : await fetchConsoleConfig();
  if (!config) {
    auth.config = null;
    resuming = false;
    applyRoute();
    loadOverview();
    accountNote("Server unreachable", () => {
      accountNote("Checking sign-in…");
      initAuth();
    });
    return;
  }
  auth.config = config;
  if (!auth.config.authEnabled) {
    resuming = false;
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
      resuming = false;
      renderAccount(null);
      applyRoute();
    }
  } catch (error) {
    console.error(error);
    resuming = false;
    signedOutLocally("Sign-in failed. Please try again.");
  }
}

/* ---------- Navigation: one page per platform service (hash routes, so tokens stay in memory) ---------- */

const PAGES = ["overview", "iam", "compute", "storage", "network", "monitoring", "usage", "settings"];
const PAGE_TITLES = {
  overview: "Overview", iam: "Identity & Access", compute: "Compute", storage: "Object Storage",
  network: "Networking", monitoring: "Monitoring", usage: "Usage", settings: "Settings"
};
const NETWORK_TYPES = ["network.vpc", "network.subnet", "network.firewall-rule", "network.public-ip"];
const WORKSPACE_VIEWS = {
  overview: [null, "Resources", ""],
  compute: [["compute.vm"], "Virtual machines", ""],
  network: [NETWORK_TYPES, "Networks, subnets, firewall rules and public IPs", "Create a virtual network first; subnets, rules and addresses belong to one."],
  storage: [["storage.bucket"], "Buckets", "A bucket holds files. Who may see and change them is fixed when it is created."]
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

/** True from the start of the page until the sign-in is known, when the person was signed in before the reload. */
let resuming = !!sessionStorage.getItem(SIGNED_IN_KEY) || new URLSearchParams(window.location.search).has("code");

/** Which parts this person may see; they appear at once and fill in, so a page does not jump while it loads. */
function showSections() {
  const place = signedIn() ? { orgId: workspace.orgId, admin: roleAtLeast("ADMIN") } : resuming ? rememberedPlace() : {};
  const known = signedIn() || resuming;
  const org = !!place.orgId;
  const visible = { "storage-section": org, "bucket-section": org, "instance-section": org, "iam-overview": org, "iam-users": org,
    "iam-roles": known, "iam-policies": org, "iam-audit": place.admin, "sa-section": place.admin, "usage-section": place.admin,
    "monitoring-section": known, "settings-section": known, "iam-admin-note": org && !place.admin, "iam-tabs": known };
  Object.entries(visible).forEach(([id, on]) => { document.getElementById(id).hidden = !on; });
  if (resuming) ["workspace-section", "context-section", "resource-area"].forEach(id => { document.getElementById(id).hidden = !org; });
  document.getElementById("hero").hidden = known;
}

let currentRoute = null;

async function applyRoute() {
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
    if (a.dataset.key === (route.key === "iam/api-keys" ? "iam/service-accounts" : route.key)) a.setAttribute("aria-current", "page"); else a.removeAttribute("aria-current");
  });
  const tab = document.querySelector("#iam-tabs [aria-current]");
  if (tab) tab.parentElement.scrollLeft = tab.offsetLeft - tab.parentElement.offsetLeft - 40; // one scrolling row on phones
  setText("page-title", PAGE_TITLES[route.page]);
  document.title = PAGE_TITLES[route.page] + " · ASAA Cloud Console";
  if (document.body.classList.contains("nav-open")) setNavigation(false);
  document.getElementById("signin-needed").hidden = signedIn() || resuming || !auth.config;
  document.getElementById("signin-needed-button").hidden = !(auth.config && auth.config.authEnabled);
  const orgNeeded = signedIn() && !!workspace.me && !currentOrg() && route.key !== "iam/roles";
  document.getElementById("org-needed").hidden = !orgNeeded;
  if (orgNeeded) {
    setText("org-needed-id", workspace.me.id);
    setText("org-needed-invite", workspace.me.emailVerified ? "ask an admin of an existing one to invite " + workspace.me.email
      + " (the invitation then appears here), or to add you with your user id:"
      : "ask an admin of an existing one to add you with your user id (your sign-in provider has not verified an email address, so an invitation cannot reach you):");
  }
  showSections();
  if (changed) window.scrollTo(0, 0);
  if (changed && route.page !== "overview") document.getElementById("page-title").focus({ preventScroll: true });
  if (!signedIn()) return;
  await loadPage(route);
}

async function loadPage(route) {
  if (Date.now() - overview.at > 30000) loadOverview();
  if (!currentOrg() && !["iam/roles", "monitoring", "settings"].includes(route.key)) return;
  const view = WORKSPACE_VIEWS[route.key];
  try {
    if (view) {
      const filterChanged = workspace.typeFilter !== view[0];
      workspace.typeFilter = view[0];
      setText("ws-title", view[1]);
      setText("ws-desc", view[2]);
      if (filterChanged && workspace.types) renderTypeOptions();
      if (filterChanged) {
        const list = document.getElementById("resource-list");
        if (workspace.resources) list.replaceChildren(); // another page's rows go at once, not one by one
        delete list.dataset.filled;
        if (workspace.resources) renderResources(workspace.resources);
      }
      await loadResources();
    } else if (route.key === "storage/bucket" && route.id) await loadBucket(route.id);
    else if (route.key === "compute/instance" && route.id) await loadInstance(route.id);
    else if (route.page === "iam") await loadIam(route);
    else if (route.page === "monitoring") await loadMonitoring();
    else if (route.page === "usage") await loadUsage();
    else if (route.page === "settings") await loadSettings();
  } catch (error) {
    console.error(error);
    if (error instanceof TypeError) showAuthError(OFFLINE_TEXT);
  }
}

/** What a page asks for, sent at once before the page itself starts: nothing waits for an earlier answer. */
function prefetchPage(route, admin = canAdmin()) {
  const org = orgPath();
  const project = workspace.projectId ? projectsPath() + "/" + workspace.projectId : null;
  const catalogue = [org + "/resource-types", org + "/providers"];
  const limits = Object.values(pageDataPaths());
  const pages = {
    overview: [...catalogue, ...limits, project && project + "/resources"],
    compute: [...catalogue, ...limits, project && project + "/resources"],
    network: [...catalogue, ...limits, project && project + "/resources"],
    storage: [...catalogue, ...limits, project && project + "/resources", project && project + "/buckets", org + "/storage/usage"],
    "compute/instance": [...catalogue, org + "/members", project && project + "/resources/" + route.id, project && project + "/resources/" + route.id + "/operations"],
    "storage/bucket": [org + "/storage/usage", project && project + "/buckets/" + route.id],
    iam: [org + "/members", admin && org + "/service-accounts"],
    "iam/users": [org + "/members", admin && org + "/invitations"],
    "iam/service-accounts": [admin && org + "/service-accounts"],
    "iam/policies": [...catalogue, org + "/members", org + "/policy"],
    "iam/audit": [org + "/members", admin && org + "/service-accounts", admin && org + "/audit-events?limit=100"],
    usage: catalogue,
    settings: [org + "/quotas", org + "/storage/usage"]
  };
  prefetch([org + "/projects", ...(pages[route.key] || [])].filter(Boolean));
}

const OFFLINE_TEXT = "The server could not be reached. Check your connection and try again.";

window.addEventListener("hashchange", () => {
  showAuthError("");
  applyRoute();
  if (signedIn()) loadMyInvitations();
});

// Choosing the page that is already open refreshes it.
document.getElementById("main-nav").addEventListener("click", event => {
  const link = event.target.closest("a");
  if (link && currentRoute && link.hash === "#/" + (currentRoute.key === "overview" ? "" : currentRoute.key)) applyRoute();
});

// A request that never reached the server (fetch rejects with TypeError) must not leave a button silently dead.
window.addEventListener("unhandledrejection", event => {
  if (event.reason instanceof TypeError) showAuthError(OFFLINE_TEXT);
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
  update(table.tBodies[0], ...rows);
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
  const pair = document.createElement("div");
  const dt = document.createElement("dt");
  dt.textContent = label;
  const dd = document.createElement("dd");
  dd.textContent = value == null || value === "" ? "–" : String(value);
  pair.append(dt, dd);
  return pair;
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

const storage = { usage: null, bucket: null, shown: null, prefix: "" };

function files(count) {
  return count + " file" + (count === 1 ? "" : "s");
}

function storageMeter(u) {
  return limitMeter("File storage", u.usedBytes, u.limitBytes, formatBytes(u.usedBytes) + " of " + formatBytes(u.limitBytes) + " used");
}

function bucketsPath() {
  return projectsPath() + "/" + workspace.projectId + "/buckets";
}

/** What the organization stores, and how much each bucket of the project holds (shown in the bucket list). */
async function loadStorage() {
  const orgAtStart = workspace.orgId;
  const [usage, buckets] = await Promise.all([getJson(orgPath() + "/storage/usage"), workspace.projectId ? getJson(bucketsPath()) : null]);
  if (workspace.orgId !== orgAtStart) return;
  storage.usage = usage.ok ? usage.data : null;
  const u = storage.usage;
  setText("storage-usage-line", u ? files(u.objectCount) + " · one file may be up to " + formatBytes(u.maxObjectBytes)
    + " · kept in: " + u.backend + (u.persistent ? "" : " (not permanent)") : usage.problem);
  update(document.getElementById("storage-meter"), ...(u ? [storageMeter(u)] : []));
  if (buckets && buckets.ok) workspace.bucketFiles = Object.fromEntries(buckets.data.map(b => [b.id, b]));
}

async function loadBucket(bucketId) {
  if (storage.shown !== bucketId) {
    storage.shown = bucketId;
    storage.prefix = "";
    document.getElementById("object-filter").reset();
    setText("bucket-title", ((workspace.resources || []).find(r => r.id === bucketId) || { name: "Bucket" }).name);
    setText("bucket-meta", "");
    forget(document.getElementById("object-list"));
  }
  closeShareLink();
  setText("object-error", "");
  const [answer, usage] = await Promise.all([getJson(bucketsPath() + "/" + bucketId), getJson(orgPath() + "/storage/usage", { maxAge: 60000 })]);
  if (storage.shown !== bucketId) return;
  storage.usage = usage.ok ? usage.data : null;
  if (!answer.ok) {
    storage.bucket = null;
    setText("bucket-title", "Bucket");
    setText("bucket-meta", answer.problem);
    document.getElementById("upload-form").hidden = true;
    syncList(document.getElementById("object-list"), [], null, null, "Choose a bucket from the list of all buckets.");
    return;
  }
  const bucket = answer.data;
  storage.bucket = bucket;
  setText("bucket-title", bucket.name);
  setText("bucket-meta", files(bucket.objectCount) + " · " + formatBytes(bucket.sizeBytes) + " · " + bucketAccess(bucket.readRole, bucket.writeRole));
  const canUpload = roleAtLeast(bucket.writeRole) && bucket.state === "ACTIVE";
  document.getElementById("upload-form").hidden = !canUpload;
  setText("upload-limit", storage.usage ? "Up to " + formatBytes(storage.usage.maxObjectBytes) + "." : "");
  await loadObjects();
}

async function loadObjects() {
  const bucket = storage.bucket;
  const list = document.getElementById("object-list");
  if (!bucket) return;
  if (!roleAtLeast(bucket.readRole)) {
    syncList(list, [], null, null, "Your role cannot see this bucket's files. Only " + roleAndUp(bucket.readRole) + " can.");
    return;
  }
  const params = new URLSearchParams({ limit: "200" });
  if (storage.prefix) params.set("prefix", storage.prefix);
  const prefix = storage.prefix;
  const answer = await getJson(bucketsPath() + "/" + bucket.id + "/objects?" + params.toString());
  if (storage.bucket !== bucket || storage.prefix !== prefix) return;
  const empty = !answer.ok ? answer.problem : prefix ? "No file path starts with that text."
    : "This bucket is empty." + (roleAtLeast(bucket.writeRole) ? " Upload the first file above." : "");
  const canWriteBucket = roleAtLeast(bucket.writeRole);
  syncList(list, answer.ok ? answer.data : [], o => o.id, o => {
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
  }, empty);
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
  if (!await ask({ title: "Delete " + object.key + "?", text: "This cannot be undone, and share links to it stop working.", action: "Delete" })) return;
  const response = await apiFetch(bucketsPath() + "/" + storage.bucket.id + "/objects/" + object.id, { method: "DELETE" });
  const problem = response.ok ? "" : await problemText(response);
  if (response.ok) notify(object.key + " deleted.");
  await loadBucket(storage.bucket.id);
  setText("object-error", problem);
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

async function loadInstance(resourceId, options) {
  clearTimeout(workspace.instanceTimer);
  if (workspace.instanceId !== resourceId) {
    workspace.instanceId = resourceId;
    ["instance-facts", "instance-actions", "instance-ops"].forEach(id => forget(document.getElementById(id)));
    setText("instance-error", "");
    setText("instance-title", "Virtual machine");
    setText("instance-meta", "");
    document.getElementById("instance-sim").hidden = true;
    const listed = (workspace.resources || []).find(r => r.id === resourceId);
    if (listed) renderInstance(listed);
  }
  const path = resourcesPath() + "/" + resourceId;
  const [answer, history] = await Promise.all([getJson(path, options), getJson(path + "/operations", options), loadCatalogue(), loadMembers()]);
  if (currentRoute.id !== resourceId || path !== resourcesPath() + "/" + resourceId) return;
  if (!answer.ok) {
    setText("instance-title", "Virtual machine");
    setText("instance-meta", answer.problem);
    ["instance-facts", "instance-actions"].forEach(id => document.getElementById(id).replaceChildren());
    syncList(document.getElementById("instance-ops"), [], null, null, "Choose a machine from the list of all virtual machines.");
    return;
  }
  renderInstance(answer.data);
  if (history.ok) {
    syncList(document.getElementById("instance-ops"), history.data.slice().reverse(), o => o.id, o => {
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
    }, "Nothing has happened yet.");
  }
  clearTimeout(workspace.instanceTimer);
  const delay = refreshDelay([answer.data]);
  if (delay) workspace.instanceTimer = setTimeout(() => { if (currentRoute.id === resourceId) loadInstance(resourceId, { quiet: true }); }, delay);
}

function renderInstance(r) {
  setText("instance-title", r.name);
  update(document.getElementById("instance-meta"), "Created ", timeNode(r.createdAt), " by " + memberLabel(r.createdBy));
  document.getElementById("instance-sim").hidden = !r.simulated;
  update(document.getElementById("instance-facts"), ...[["State", plain(shownState(r))], ["Power", plain(r.powerState) + (r.simulated ? " (simulated)" : "")],
    ["Operating system", r.spec.image], ["vCPUs", r.spec.vcpus], ["Memory", r.spec.memoryGb + " GiB"], ["Boot disk", r.spec.diskGb + " GiB"],
    ["Provider", r.simulated ? r.provider + " (simulated)" : providerLabel(r)], ["Provider id", r.providerResourceId],
    ...(r.address ? [["Address", r.address], ["Sign in", "ssh ubuntu@" + r.address]] : []),
    ...(r.spec.subnet ? [["Subnet", r.spec.subnet]] : []),
    ...(shownState(r) !== r.state ? [["Free machine", capacityWaitText(r.activeOperation)]] : []),
    ...(r.failureReason ? [["Last error", r.failureReason]] : [])].map(([label, value]) => kv(label, value)));
  const buttons = [];
  if (canWrite() && !r.activeOperation && r.state === "ACTIVE") buttons.push(...powerActions(r, () => loadInstance(r.id)));
  if (canWrite() && (r.activeOperation ? r.activeOperation.waitingForCapacity : r.state === "ACTIVE" || r.state === "FAILED")) {
    const remove = button("Delete", async () => {
      const path = resourcesPath();
      if (!await ask({ title: "Delete " + r.name + "?", text: "This cannot be undone.", action: "Delete" })) return;
      const response = await apiFetch(path + "/" + r.id, { method: "DELETE" });
      setText("instance-error", response.ok ? "" : await problemText(response));
      if (!response.ok) return;
      notify(r.name + " is being deleted.");
      if (!mergeResource(await response.json(), path)) return;
      window.location.hash = "#/compute";
    }, true);
    remove.classList.add("danger");
    remove.setAttribute("aria-label", "Delete " + r.name);
    buttons.push(remove);
  }
  update(document.getElementById("instance-actions"), ...buttons);
}

/* ---------- Identity & Access ---------- */

async function loadIam(route) {
  const admin = roleAtLeast("ADMIN");
  if (route.key === "iam") {
    setText("iam-role", plain(myRole()));
    setText("iam-provider", auth.config && auth.config.issuer ? new URL(auth.config.issuer).host : "–");
    if (!admin) setText("iam-sa", "Admins only");
    const count = id => answer => setText(id, answer.ok ? String(answer.data.length) : "–");
    await Promise.all([show(orgPath() + "/members", count("iam-members")), admin ? show(serviceAccountsPath(), count("iam-sa")) : null]);
  } else if (route.key === "iam/users") {
    setText("invite-done", "");
    setText("invite-error", "");
    setText("member-form-error", "");
    toggleForm("invite", false);
    toggleForm("member", false);
    await loadMembersPage();
  } else if (route.key === "iam/roles") {
    await loadRoles();
  } else if (route.key === "iam/service-accounts" || route.key === "iam/api-keys") {
    await loadServiceAccounts();
  } else if (route.key === "iam/policies") {
    await loadPolicyPage();
  } else if (route.key === "iam/audit") {
    if (admin) await loadAudit();
  }
}

async function loadMembersPage() {
  const admin = roleAtLeast("ADMIN");
  document.getElementById("member-actions").hidden = !admin;
  await Promise.all([admin ? loadInvitations() : null, show(orgPath() + "/members", answer => renderMembers(answer, admin))]);
}

function renderMembers(answer, admin) {
  syncList(document.getElementById("member-list"), answer.ok ? answer.data : [], m => m.userId, m => {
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
      select.addEventListener("change", () => setMemberRole(m.userId, select, m.role));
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
  }, answer.problem || "No members.");
}

async function loadInvitations() {
  await show(orgPath() + "/invitations", renderInvitations);
}

function renderInvitations(answer) {
  document.getElementById("invitation-area").hidden = answer.ok && answer.data.length === 0;
  syncList(document.getElementById("invitation-list"), answer.ok ? answer.data : [], i => i.id, i => {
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
  }, answer.problem || "No invitations.");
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
    toggleForm("invite", false);
    document.getElementById("invite-new").focus();
    setText("invite-done", "Invitation saved. No email is sent: tell " + email + " to sign in to this console with that address and accept it.");
    await loadInvitations();
  } finally {
    submit.disabled = false;
  }
}

async function withdrawInvitation(invitation) {
  if (!await ask({ title: "Withdraw the invitation for " + invitation.email + "?", action: "Withdraw" })) return;
  const response = await apiFetch(orgPath() + "/invitations/" + invitation.id, { method: "DELETE" });
  if (response.ok) notify("Invitation withdrawn.");
  setText("invite-error", response.ok ? "" : await problemText(response));
  await loadInvitations();
}

async function setMemberRole(userId, select, previous) {
  const role = select.value;
  setText("member-form-error", "");
  if (role !== previous && !await ask({ title: "Change this member's role?", text: "From " + plain(previous) + " to " + plain(role) + ".",
    action: "Change role", danger: false })) {
    select.value = previous;
    return;
  }
  const response = await apiFetch(orgPath() + "/members/" + encodeURIComponent(userId), {
    method: "PUT", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ role })
  });
  if (response.ok) {
    notify("Role changed to " + plain(role) + ".");
  } else {
    select.value = previous;
    setText("member-form-error", await problemText(response));
  }
  await loadMembersPage();
}

async function removeMember(userId, label) {
  if (!await ask({ title: "Remove " + label + " from this organization?", text: "They lose access at once.", action: "Remove" })) return;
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
  toggleForm("member", false);
  document.getElementById("member-new").focus();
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
  await show("/api/v1/iam/roles", renderRoles, { maxAge: 300000 });
}

function renderRoles(answer) {
  const model = answer.data || { roles: [], permissions: [] };
  syncList(document.getElementById("role-list"), model.roles, r => r.role, r => {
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
  }, answer.problem);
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
  const path = orgPath() + "/policy";
  await Promise.all([loadCatalogue(), loadMembers(), getJson(path)]);
  await show(path, renderPolicyPage, { maxAge: 2000 });
}

function renderPolicyPage(answer) {
  const summary = document.getElementById("policy-summary");
  const editors = [document.getElementById("policy-form"), document.getElementById("policy-advanced")];
  if (!answer.ok) {
    summary.textContent = answer.problem;
    editors.forEach(e => { e.hidden = true; });
    return;
  }
  const view = answer.data;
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
  if (!await ask({ ...question, danger: false })) return;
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
    return putPolicy(policy, { title: "Save this policy?", action: "Save", text: nothing ? "Every kind is unticked, so nobody can create anything."
      : "It applies to everything created from now on." }, "policy-error");
  });
  document.getElementById("policy-reset").addEventListener("click", () =>
    putPolicy({}, { title: "Restore the default policy?", text: "Everything may then be created without an approval.", action: "Restore" }, "policy-error"));
  document.getElementById("policy-json-form").addEventListener("submit", event => {
    event.preventDefault();
    let policy;
    try {
      policy = JSON.parse(document.getElementById("policy-json").value || "{}");
    } catch (error) {
      setText("policy-json-error", "This is not valid JSON.");
      return;
    }
    return putPolicy(policy, { title: "Replace the whole policy with this JSON?", action: "Replace" }, "policy-json-error");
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
  const path = orgPath() + "/audit-events?limit=100";
  if (lastAnswer(path)) renderAudit(lastAnswer(path));
  const [events, accounts] = await Promise.all([getJson(path), getJson(serviceAccountsPath(), { maxAge: 60000 }), loadMembers()]);
  if (!path.startsWith(orgPath())) return; // the user switched organization meanwhile
  if (accounts.ok) serviceAccounts.accounts = accounts.data;
  renderAudit(events);
}

function renderAudit(answer) {
  setText("audit-error", answer.ok ? "" : answer.problem);
  const events = answer.ok ? answer.data : [];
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
  await show("/api/v1/platform/monitoring", renderMonitoring);
}

function renderMonitoring(answer) {
  if (!answer.ok) {
    fillTable("health-table", [row(cell(answer.problem))]);
    return;
  }
  const m = answer.data;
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
  update(document.getElementById("http-stats"),
    statTile("API requests", h ? h.requests : null),
    statTile("Requests that failed here", h && h.serverErrorRate != null ? (h.serverErrorRate * 100).toFixed(2) + " %" : null),
    statTile("Requests refused (4xx)", h ? h.clientErrors : null),
    statTile("Average response", h ? formatMs(h.meanMs) : null),
    statTile("Slowest recent response", h ? formatMs(h.maxMs) : null));
  fillTable("endpoint-table", (m.endpoints || []).map(e => row(
    cell(e.method + " " + e.uri, "mono"), cell(e.requests), cell(e.serverErrors), cell(formatMs(e.meanMs)), cell(formatMs(e.maxMs)))));
  const r = m.resources || {};
  const o = m.operations || {};
  update(document.getElementById("runtime-stats"),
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
  if (!roleAtLeast("ADMIN")) return;
  setText("usage-error", "");
  const period = document.getElementById("usage-period").value;
  const orgAtStart = workspace.orgId;
  const range = usageWindow(period);
  const [answer] = await Promise.all([getJson(orgPath() + "/usage?" + new URLSearchParams({ from: range.from.toISOString(), to: range.to.toISOString() })), loadCatalogue()]);
  // Another organization or period was chosen meanwhile: its own request fills the page.
  if (workspace.orgId !== orgAtStart || document.getElementById("usage-period").value !== period) return;
  const empty = document.getElementById("usage-empty");
  const table = document.getElementById("usage-table-wrap");
  if (!answer.ok) {
    document.getElementById("usage-stats").replaceChildren();
    empty.hidden = true;
    table.hidden = true;
    setText("usage-error", answer.problem);
    return;
  }
  const report = answer.data;
  const utcDay = value => new Intl.DateTimeFormat([], { year: "numeric", month: "short", day: "numeric", timeZone: "UTC" }).format(new Date(value));
  setText("usage-range", "How long each resource existed from " + utcDay(report.from) + " to " + utcDay(new Date(report.to).getTime() - 1)
    + " (UTC). There are no prices and nothing is charged.");
  update(document.getElementById("usage-stats"),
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
  const me = workspace.me || {};
  const config = auth.config || {};
  const org = currentOrg();
  const userId = kv("Your user id", me.id);
  const copy = button("Copy id", copyUserId);
  copy.className = "btn btn-secondary btn-small";
  userId.lastChild.append(" ", copy);
  update(document.getElementById("settings-facts"), kv("Signed in as", me.email || me.displayName), userId,
    kv("Sign-in provider", config.issuer), kv("Sign-in client", config.clientId),
    kv("Times are shown in", Intl.DateTimeFormat().resolvedOptions().timeZone + " (from this browser)"),
    kv("Organization", org ? org.name + " (" + plain(org.role) + ")" : null), kv("Organization id", org ? org.id : null));
  const list = document.getElementById("settings-quotas");
  if (!org) {
    update(list, emptyNote("Create or join an organization first."));
    return;
  }
  const render = () => {
    const quotas = lastAnswer(orgPath() + "/quotas");
    const usage = lastAnswer(orgPath() + "/storage/usage");
    const items = quotas ? quotas.data.map(q => limitMeter(q.description, q.used, q.limit, q.used + " of " + q.limit + " used")) : [];
    if (usage) items.push(storageMeter(usage.data));
    if (items.length) update(list, ...items);
    return items.length > 0;
  };
  if (lastAnswer(orgPath() + "/quotas")) render();
  await Promise.all([getJson(orgPath() + "/quotas"), getJson(orgPath() + "/storage/usage")]);
  if (currentOrg() === org && !render()) update(list, emptyNote("The limits could not be loaded."));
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
  document.getElementById("hero-signin").addEventListener("click", () => startSignIn(false));
  document.getElementById("audit-export").addEventListener("click", exportAudit);
  document.getElementById("monitoring-refresh").addEventListener("click", loadMonitoring);
}

bindPages();
// The page is about to go to the sign-in provider and come back: the status is asked for after that.
if (!resuming || new URLSearchParams(window.location.search).has("state")) loadOverview();
applyRoute();

initAuth();
