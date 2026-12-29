package com.asaa.cloud.iam;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

class ApiKeySecretTest {

    @Test
    void generatedKeysParseBackToTheirIdAndMatchTheirHash() {
        UUID id = UUID.randomUUID();
        ApiKeySecret.Generated key = ApiKeySecret.generate(id);
        assertThat(key.token()).startsWith("asaa_sk_").hasSize(8 + 32 + 1 + 43);
        assertThat(key.hash()).hasSize(32);

        ApiKeySecret.Parsed parsed = ApiKeySecret.parse(key.token()).orElseThrow();
        assertThat(parsed.keyId()).isEqualTo(id);
        assertThat(ApiKeySecret.matches(parsed.secret(), key.hash())).isTrue();
    }

    @Test
    void everyKeyIsDifferentAndAWrongSecretDoesNotMatch() {
        UUID id = UUID.randomUUID();
        ApiKeySecret.Generated a = ApiKeySecret.generate(id);
        ApiKeySecret.Generated b = ApiKeySecret.generate(id);
        assertThat(a.token()).isNotEqualTo(b.token());
        String secretOfB = ApiKeySecret.parse(b.token()).orElseThrow().secret();
        assertThat(ApiKeySecret.matches(secretOfB, a.hash())).isFalse();
        assertThat(ApiKeySecret.matches(secretOfB, null)).isFalse();
    }

    @Test
    void malformedTokensAreRejected() {
        String valid = ApiKeySecret.generate(UUID.randomUUID()).token();
        assertThat(ApiKeySecret.parse(null)).isEmpty();
        assertThat(ApiKeySecret.parse("")).isEmpty();
        assertThat(ApiKeySecret.parse("eyJhbGciOiJSUzI1NiJ9.e30.sig")).isEmpty();
        assertThat(ApiKeySecret.parse(valid + "x")).isEmpty();
        assertThat(ApiKeySecret.parse(valid.substring(0, valid.length() - 1))).isEmpty();
        assertThat(ApiKeySecret.parse(valid.substring(0, 40) + "-" + valid.substring(41))).isEmpty();
        assertThat(ApiKeySecret.parse(valid.substring(0, 8) + "G" + valid.substring(9))).isEmpty();
        assertThat(ApiKeySecret.parse(valid.substring(0, valid.length() - 1) + "="))
            .isEmpty();
        assertThat(ApiKeySecret.looksLikeKey("Bearer asaa_sk_")).isFalse();
    }
}
