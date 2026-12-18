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

async function loadSignedInView() {
  const response = await apiFetch("/api/v1/me");
  if (!response.ok) throw new Error("Could not load your account (" + response.status + ")");
  const me = await response.json();
  renderAccount(me);
  renderOrganizations(me.organizations);
  document.getElementById("org-section").hidden = false;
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

async function initAuth() {
  try {
    const response = await fetch("/api/v1/platform/console-config", { headers: { Accept: "application/json" } });
    auth.config = await response.json();
  } catch (error) {
    auth.config = { authEnabled: false };
  }
  if (!auth.config.authEnabled) {
    renderAccount(null);
    return;
  }
  document.getElementById("org-form").addEventListener("submit", createOrganization);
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
