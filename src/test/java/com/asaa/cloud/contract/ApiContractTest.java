package com.asaa.cloud.contract;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** The contract check itself must catch what it claims to catch; otherwise every passing IT proves nothing. */
class ApiContractTest {

    private static final ApiContract CONTRACT = ApiContract.get();
    private static final String ORG = "/api/v1/organizations/6f1c3c55-6a0e-4a43-9a43-3b7b9e1f2a10";
    private static final String JSON = "application/json";
    private static final String VALID = "{\"id\":\"6f1c3c55-6a0e-4a43-9a43-3b7b9e1f2a10\",\"slug\":\"acme\",\"name\":\"Acme\",\"role\":\"OWNER\"}";

    @Test
    void aDocumentedResponseWithAMatchingBodyPasses() {
        assertThatCode(() -> CONTRACT.check("GET", ORG, 200, JSON, VALID)).doesNotThrowAnyException();
        // null counts as an absent field
        assertThatCode(() -> CONTRACT.check("GET", ORG, 200, JSON,
            "{\"id\":\"6f1c3c55-6a0e-4a43-9a43-3b7b9e1f2a10\",\"slug\":\"acme\",\"name\":null,\"role\":\"OWNER\"}"))
            .doesNotThrowAnyException();
        assertThatCode(() -> CONTRACT.check("GET", ORG, 404, "application/problem+json",
            "{\"type\":\"about:blank\",\"title\":\"Not found\",\"status\":404,\"detail\":\"x\",\"instance\":\"/x\",\"extension\":1}"))
            .doesNotThrowAnyException();
        assertThatCode(() -> CONTRACT.check("GET", ORG, 401, null, "")).doesNotThrowAnyException();
        // outside the versioned API: not checked
        assertThatCode(() -> CONTRACT.check("GET", "/actuator/health", 200, JSON, "{}")).doesNotThrowAnyException();
    }

    @Test
    void undocumentedPathsMethodsAndStatusesFail() {
        assertThatThrownBy(() -> CONTRACT.check("GET", "/api/v1/nowhere", 200, JSON, "{}"))
            .isInstanceOf(AssertionError.class).hasMessageContaining("undocumented path");
        assertThatThrownBy(() -> CONTRACT.check("PATCH", ORG, 200, JSON, VALID))
            .isInstanceOf(AssertionError.class).hasMessageContaining("undocumented method");
        assertThatThrownBy(() -> CONTRACT.check("GET", ORG, 418, JSON, VALID))
            .isInstanceOf(AssertionError.class).hasMessageContaining("status 418 is not documented for getOrganization");
    }

    @Test
    void bodiesThatDoNotMatchTheSchemaFail() {
        assertThatThrownBy(() -> CONTRACT.check("GET", ORG, 200, JSON,
                "{\"id\":\"6f1c3c55-6a0e-4a43-9a43-3b7b9e1f2a10\",\"slug\":\"acme\",\"name\":\"Acme\",\"role\":\"OWNER\",\"secret\":\"x\"}"))
            .isInstanceOf(AssertionError.class).hasMessageContaining("does not match the contract");
        assertThatThrownBy(() -> CONTRACT.check("GET", ORG, 200, JSON,
                "{\"id\":\"6f1c3c55-6a0e-4a43-9a43-3b7b9e1f2a10\",\"slug\":\"acme\",\"name\":\"Acme\",\"role\":\"EMPEROR\"}"))
            .isInstanceOf(AssertionError.class).hasMessageContaining("does not match the contract");
        assertThatThrownBy(() -> CONTRACT.check("GET", ORG, 200, JSON,
                "{\"id\":\"6f1c3c55-6a0e-4a43-9a43-3b7b9e1f2a10\",\"slug\":42,\"name\":\"Acme\",\"role\":\"OWNER\"}"))
            .isInstanceOf(AssertionError.class).hasMessageContaining("does not match the contract");
    }

    @Test
    void bodyPresenceAndContentTypeMustMatch() {
        assertThatThrownBy(() -> CONTRACT.check("GET", ORG, 401, JSON, "{\"oops\":true}"))
            .isInstanceOf(AssertionError.class).hasMessageContaining("documented without a body");
        assertThatThrownBy(() -> CONTRACT.check("GET", ORG, 200, JSON, ""))
            .isInstanceOf(AssertionError.class).hasMessageContaining("documents a body");
        assertThatThrownBy(() -> CONTRACT.check("GET", ORG, 200, "text/html", VALID))
            .isInstanceOf(AssertionError.class).hasMessageContaining("does not document content type");
    }
}
