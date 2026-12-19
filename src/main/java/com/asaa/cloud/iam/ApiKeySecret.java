package com.asaa.cloud.iam;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * The API key format (IAM-10): {@code asaa_sk_<key id: 32 hex>_<secret: 43 base64url chars>}.
 * The secret is 256 random bits, so a single SHA-256 (no slow hash) is enough to store it safely; only that hash is
 * kept. The key id lets the server find the row without searching by secret. The fixed prefix lets secret scanners
 * recognise leaked keys and lets the server tell API keys from JWTs before parsing them.
 */
public final class ApiKeySecret {

    public static final String PREFIX = "asaa_sk_";
    private static final int ID_HEX = 32;
    private static final int SECRET_BYTES = 32;
    private static final int SECRET_CHARS = 43;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** A parsed key: which row to look up, and the secret to check against that row's hash. */
    public record Parsed(UUID keyId, String secret) {
    }

    /** A new key: the full token (shown once, never stored) and the hash to store. */
    public record Generated(String token, byte[] hash) {
    }

    private ApiKeySecret() {
    }

    public static boolean looksLikeKey(String token) {
        return token != null && token.startsWith(PREFIX);
    }

    public static Generated generate(UUID keyId) {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        String secret = ENCODER.encodeToString(bytes);
        return new Generated(PREFIX + HexFormat.of().formatHex(uuidBytes(keyId)) + "_" + secret, hash(secret));
    }

    /** Strict parse: wrong length, wrong separator or wrong alphabet means "not a valid key". */
    public static Optional<Parsed> parse(String token) {
        if (!looksLikeKey(token) || token.length() != PREFIX.length() + ID_HEX + 1 + SECRET_CHARS) {
            return Optional.empty();
        }
        String id = token.substring(PREFIX.length(), PREFIX.length() + ID_HEX);
        if (token.charAt(PREFIX.length() + ID_HEX) != '_' || !id.matches("[0-9a-f]{32}")) {
            return Optional.empty();
        }
        String secret = token.substring(PREFIX.length() + ID_HEX + 1);
        if (!secret.matches("[A-Za-z0-9_-]{43}")) {
            return Optional.empty();
        }
        byte[] raw = HexFormat.of().parseHex(id);
        long high = 0;
        long low = 0;
        for (int i = 0; i < 8; i++) {
            high = (high << 8) | (raw[i] & 0xff);
            low = (low << 8) | (raw[i + 8] & 0xff);
        }
        return Optional.of(new Parsed(new UUID(high, low), secret));
    }

    public static byte[] hash(String secret) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }

    /** Constant-time comparison, so response timing does not reveal how much of a guessed secret was right. */
    public static boolean matches(String secret, byte[] storedHash) {
        return storedHash != null && MessageDigest.isEqual(hash(secret), storedHash);
    }

    private static byte[] uuidBytes(UUID id) {
        byte[] out = new byte[16];
        long high = id.getMostSignificantBits();
        long low = id.getLeastSignificantBits();
        for (int i = 7; i >= 0; i--) {
            out[i] = (byte) high;
            out[i + 8] = (byte) low;
            high >>>= 8;
            low >>>= 8;
        }
        return out;
    }
}
