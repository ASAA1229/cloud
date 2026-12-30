package com.asaa.cloud.web;

import java.util.List;
import java.util.Set;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;

/**
 * The OpenAPI contract of the versioned API (DEV-02), generated from the controllers and served at /v3/api-docs only
 * when springdoc.api-docs.enabled is true (ASAA_CLOUD_API_DOCS_ENABLED; off by default, so production does not publish it).
 * The reviewed copy is committed as contracts/asaa-cloud-api/v1/openapi.json; OpenApiContractIT fails when the two
 * differ, and every integration test checks real responses against the committed copy.
 * This class adds what annotations cannot express once for all operations: the bearer-token scheme, the RFC 9457
 * problem schema, and the error responses every operation can return.
 */
@Configuration
public class OpenApiConfig {

    /** Operations anyone may call without a token. Must match SecurityConfig. */
    public static final Set<String> PUBLIC_PATHS = Set.of(
        "/api/v1/platform/overview", "/api/v1/platform/console-config", "/.well-known/asaa-service",
        "/api/v1/storage/signed/{objectId}");

    private static final String PROBLEM_REF = "#/components/schemas/Problem";

    @Bean
    OpenAPI asaaCloudOpenApi() {
        return new OpenAPI()
            .info(new Info()
                .title("ASAA Cloud API")
                .version("v1")
                .description("Control-plane API of ASAA Cloud: organizations, projects, provisioning, policies, approvals and "
                    + "object storage. Every error is an RFC 9457 problem (application/problem+json). Storage buckets are "
                    + "real (objects are kept in the platform database); compute and networking resources come from a "
                    + "local simulator (simulated: true, nothing real exists behind them) unless the operator connected a real "
                    + "provider; each resource names its provider."))
            .components(new Components()
                .addSecuritySchemes("bearer", new SecurityScheme()
                    .type(SecurityScheme.Type.HTTP).scheme("bearer")
                    .description("Either an access token (JWT) from the configured OIDC provider, whose audience must include "
                        + "the API audience, or a service-account API key (asaa_sk_...) for the CLI, SDKs and automation."))
                .addSchemas("Problem", problemSchema()))
            .addSecurityItem(new SecurityRequirement().addList("bearer"));
    }

    @SuppressWarnings("rawtypes")
    private static Schema problemSchema() {
        return new ObjectSchema()
            .description("RFC 9457 problem details. Extension members may be present.")
            .addProperty("type", new StringSchema().description("Problem type URI"))
            .addProperty("title", new StringSchema())
            .addProperty("status", new IntegerSchema())
            .addProperty("detail", new StringSchema())
            .addProperty("instance", new StringSchema())
            .additionalProperties(true);
    }

    /** Adds the shared error responses; public operations get an empty security requirement. */
    @Bean
    OpenApiCustomizer standardErrorResponses() {
        return api -> {
            if (api.getPaths() == null) {
                return;
            }
            api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, op) ->
                addStandardResponses(path, method, op)));
        };
    }

    private static void addStandardResponses(String path, PathItem.HttpMethod method, Operation op) {
        ApiResponses responses = op.getResponses();
        boolean isPublic = PUBLIC_PATHS.contains(path);
        boolean mutating = method != PathItem.HttpMethod.GET;
        boolean hasInput = mutating || (op.getParameters() != null && !op.getParameters().isEmpty());
        if (isPublic) {
            op.setSecurity(List.of());
        } else {
            responses.putIfAbsent("401", new ApiResponse()
                .description("Missing, expired or invalid bearer token (WWW-Authenticate challenge, no body)"));
        }
        if (hasInput) {
            problem(responses, "400", "Invalid input (validation, malformed JSON, unknown setting)");
        }
        if (path.contains("{organizationId}")) {
            problem(responses, "403", "The caller's role is too low, or the organization's policy denies the request");
            problem(responses, "404", "Not found, or the caller is not a member of the organization (indistinguishable)");
        }
        if (mutating) {
            problem(responses, "409", "Conflicts with the current state (duplicate, already decided, operation in progress)");
        }
        problem(responses, "429", "Rate limit exceeded; see the Retry-After header");
    }

    private static void problem(ApiResponses responses, String status, String description) {
        responses.putIfAbsent(status, new ApiResponse().description(description).content(new Content()
            .addMediaType("application/problem+json", new MediaType().schema(new Schema<>().$ref(PROBLEM_REF)))));
    }
}
