package com.asaa.cloud.identity;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

import com.asaa.cloud.web.ApiExceptions;

/**
 * Checks an ID token of the console client (signature, issuer, expiry, audience = console client id) and that it
 * belongs to the caller of the access token, so nobody can claim another person's name or email.
 */
public final class IdTokenVerifier {

    private final JwtDecoder decoder;

    public IdTokenVerifier(JwtDecoder decoder) {
        this.decoder = decoder;
    }

    Jwt verify(Jwt caller, String idToken) {
        Jwt verified;
        try {
            verified = decoder.decode(idToken);
        } catch (JwtException e) {
            throw new ApiExceptions.BadRequest("The ID token is not valid");
        }
        String issuer = verified.getClaimAsString("iss");
        if (issuer == null || !issuer.equals(caller.getClaimAsString("iss"))
                || verified.getSubject() == null || !verified.getSubject().equals(caller.getSubject())) {
            throw new ApiExceptions.BadRequest("The ID token belongs to another account");
        }
        return verified;
    }
}
