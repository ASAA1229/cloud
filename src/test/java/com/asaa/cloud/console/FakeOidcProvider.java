package com.asaa.cloud.console;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.util.JSONObjectUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Minimal OpenID Connect provider for browser tests that must run without Docker (no Keycloak): authorization code
 * with PKCE (S256 checked), nonce in the ID token, refresh tokens, end-session, and a JWK set. It follows Keycloak's
 * endpoint layout under the issuer, so the console's default endpoints work unchanged. There is no login page: an
 * interactive authorization request signs in whoever {@link #nextSignIn} names and sets a session cookie that
 * {@code prompt=none} requests use. Test code only; tokens are signed with a key generated per run.
 */
final class FakeOidcProvider implements AutoCloseable {

    record User(String subject, String email, String name) {
    }

    private record Grant(User user, String clientId, String redirectUri, String nonce, String challenge) {
    }

    static final String AUDIENCE = "asaa-cloud-api";
    private static final String SESSION_COOKIE = "fake_idp_session";

    private final HttpServer server;
    private final RSAKey key;
    private final String issuer;
    private final Map<String, Grant> codes = new ConcurrentHashMap<>();
    private final Map<String, Grant> refreshTokens = new ConcurrentHashMap<>();
    private final Map<String, User> sessions = new ConcurrentHashMap<>();
    private volatile User nextSignIn;
    private volatile boolean profileOnlyInIdToken;

    private FakeOidcProvider() throws IOException, JOSEException {
        key = new RSAKeyGenerator(2048).keyID(UUID.randomUUID().toString()).generate();
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/realms/test";
        String oidc = "/realms/test/protocol/openid-connect";
        server.createContext(oidc + "/auth", this::authorize);
        server.createContext(oidc + "/token", this::token);
        server.createContext(oidc + "/logout", this::logout);
        server.createContext(oidc + "/certs", exchange -> json(exchange, 200, new JWKSet(key.toPublicJWK()).toJSONObject()));
        server.start();
    }

    static FakeOidcProvider start() {
        try {
            return new FakeOidcProvider();
        } catch (IOException | JOSEException e) {
            throw new IllegalStateException("Fake OIDC provider did not start", e);
        }
    }

    String issuer() {
        return issuer;
    }

    String jwkSetUri() {
        return issuer + "/protocol/openid-connect/certs";
    }

    /** The user the next interactive authorization request signs in. */
    void nextSignIn(User user) {
        nextSignIn = user;
    }

    /** Like Auth0: access tokens carry only the subject; name and verified email are in the ID token alone. */
    FakeOidcProvider profileOnlyInIdToken() {
        profileOnlyInIdToken = true;
        return this;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void authorize(HttpExchange exchange) throws IOException {
        Map<String, String> q = parse(exchange.getRequestURI().getRawQuery());
        String redirectUri = q.get("redirect_uri");
        if (redirectUri == null || !"code".equals(q.get("response_type")) || !"S256".equals(q.get("code_challenge_method"))
                || q.get("code_challenge") == null || q.get("state") == null || q.get("nonce") == null) {
            text(exchange, 400, "bad authorization request");
            return;
        }
        String state = "state=" + enc(q.get("state"));
        User user;
        String setCookie = null;
        if ("none".equals(q.get("prompt"))) {
            user = sessions.get(cookie(exchange));
            if (user == null) {
                redirect(exchange, redirectUri + "?error=login_required&" + state, null);
                return;
            }
        } else {
            user = nextSignIn;
            if (user == null) {
                text(exchange, 400, "test did not choose a user");
                return;
            }
            String session = UUID.randomUUID().toString();
            sessions.put(session, user);
            setCookie = SESSION_COOKIE + "=" + session + "; Path=/; HttpOnly; SameSite=Lax";
        }
        String code = UUID.randomUUID().toString();
        codes.put(code, new Grant(user, q.get("client_id"), redirectUri, q.get("nonce"), q.get("code_challenge")));
        redirect(exchange, redirectUri + "?code=" + code + "&" + state, setCookie);
    }

    private void token(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().add("Access-Control-Allow-Origin", "*");
        if ("OPTIONS".equals(exchange.getRequestMethod())) {
            exchange.getResponseHeaders().add("Access-Control-Allow-Headers", "Content-Type");
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return;
        }
        Map<String, String> form;
        try (InputStream body = exchange.getRequestBody()) {
            form = parse(new String(body.readAllBytes(), StandardCharsets.UTF_8));
        }
        Grant grant;
        if ("authorization_code".equals(form.get("grant_type"))) {
            grant = codes.remove(String.valueOf(form.get("code")));
            if (grant == null || !grant.redirectUri().equals(form.get("redirect_uri"))
                    || !grant.clientId().equals(form.get("client_id"))
                    || !grant.challenge().equals(s256(String.valueOf(form.get("code_verifier"))))) {
                json(exchange, 400, Map.of("error", "invalid_grant"));
                return;
            }
        } else if ("refresh_token".equals(form.get("grant_type"))) {
            grant = refreshTokens.remove(String.valueOf(form.get("refresh_token")));
            if (grant == null) {
                json(exchange, 400, Map.of("error", "invalid_grant"));
                return;
            }
        } else {
            json(exchange, 400, Map.of("error", "unsupported_grant_type"));
            return;
        }
        String refresh = UUID.randomUUID().toString();
        refreshTokens.put(refresh, grant);
        Map<String, Object> tokens = new LinkedHashMap<>();
        tokens.put("access_token", sign(grant, List.of(AUDIENCE), null));
        tokens.put("id_token", sign(grant, List.of(grant.clientId()), grant.nonce()));
        tokens.put("refresh_token", refresh);
        tokens.put("token_type", "Bearer");
        tokens.put("expires_in", 300);
        json(exchange, 200, tokens);
    }

    private void logout(HttpExchange exchange) throws IOException {
        sessions.remove(cookie(exchange));
        String target = parse(exchange.getRequestURI().getRawQuery()).get("post_logout_redirect_uri");
        if (target == null) {
            text(exchange, 200, "signed out");
        } else {
            redirect(exchange, target, SESSION_COOKIE + "=; Path=/; Max-Age=0");
        }
    }

    private String sign(Grant grant, List<String> audience, String nonce) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
            .issuer(issuer)
            .subject(grant.user().subject())
            .audience(audience)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)))
            .claim("azp", grant.clientId());
        if (nonce != null || !profileOnlyInIdToken) {
            claims.claim("email", grant.user().email()).claim("email_verified", true).claim("name", grant.user().name());
        }
        if (nonce != null) {
            claims.claim("nonce", nonce);
        }
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String s256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String cookie(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Cookie");
        if (header == null) {
            return "";
        }
        for (String part : header.split(";")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2 && kv[0].equals(SESSION_COOKIE)) {
                return kv[1];
            }
        }
        return "";
    }

    private static Map<String, String> parse(String raw) {
        Map<String, String> values = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return values;
        }
        for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            values.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        return values;
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static void redirect(HttpExchange exchange, String location, String setCookie) throws IOException {
        exchange.getResponseHeaders().add("Location", location);
        if (setCookie != null) {
            exchange.getResponseHeaders().add("Set-Cookie", setCookie);
        }
        exchange.sendResponseHeaders(302, -1);
        exchange.close();
    }

    private static void json(HttpExchange exchange, int status, Map<String, ?> body) throws IOException {
        @SuppressWarnings("unchecked")
        byte[] bytes = JSONObjectUtils.toJSONString((Map<String, Object>) body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.getResponseHeaders().add("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void text(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
