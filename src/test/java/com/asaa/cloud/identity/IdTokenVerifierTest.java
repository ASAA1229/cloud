package com.asaa.cloud.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;

import com.asaa.cloud.web.ApiExceptions;

class IdTokenVerifierTest {

    private static Jwt token(String issuer, String subject) {
        return Jwt.withTokenValue("t").header("alg", "RS256").issuer(issuer).subject(subject).build();
    }

    private static final Jwt CALLER = token("https://idp.test/", "alice");

    @Test
    void acceptsOnlyTheCallersOwnToken() {
        Jwt own = token("https://idp.test/", "alice");
        assertThat(new IdTokenVerifier(t -> own).verify(CALLER, "x")).isSameAs(own);
        assertThatThrownBy(() -> new IdTokenVerifier(t -> token("https://idp.test/", "bob")).verify(CALLER, "x"))
            .isInstanceOf(ApiExceptions.BadRequest.class);
        assertThatThrownBy(() -> new IdTokenVerifier(t -> token("https://other.test/", "alice")).verify(CALLER, "x"))
            .isInstanceOf(ApiExceptions.BadRequest.class);
    }

    @Test
    void rejectsTokensTheDecoderRejects() {
        IdTokenVerifier verifier = new IdTokenVerifier(t -> {
            throw new BadJwtException("bad signature");
        });
        assertThatThrownBy(() -> verifier.verify(CALLER, "x")).isInstanceOf(ApiExceptions.BadRequest.class)
            .hasMessageNotContaining("signature");
    }
}
