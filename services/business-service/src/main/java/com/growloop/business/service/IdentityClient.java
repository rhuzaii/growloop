package com.growloop.business.service;

import com.growloop.business.config.BusinessProperties;
import com.growloop.platform.security.ServiceTokenProvider;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Business → Identity internal API (ADR-002). Every call ends in exactly one {@link Outcome}: success, a definitive
 * rejection (4xx with a code) or a transient failure (timeout, connection error, 5xx, 429, 401 token issues).
 */
@Component
public class IdentityClient {

    private static final Logger log = LoggerFactory.getLogger(IdentityClient.class);

    public sealed interface Outcome permits Ok, Rejected, Transient {
    }

    public record Ok(JsonNode body) implements Outcome {
    }

    public record Rejected(int status, String code) implements Outcome {
    }

    public record Transient(String reason) implements Outcome {
    }

    private final RestClient rest;
    private final ServiceTokenProvider tokens;
    private final BusinessProperties properties;
    private final JsonMapper json;

    public IdentityClient(RestClient identityRestClient, ServiceTokenProvider identityServiceToken, BusinessProperties properties,
            JsonMapper json) {
        this.rest = identityRestClient;
        this.tokens = identityServiceToken;
        this.properties = properties;
        this.json = json;
    }

    public Outcome activateOwner(UUID registrationId, String ticket, UUID businessId, String label) {
        return call(HttpMethod.POST, "/internal/v1/owner-activations", Map.of("registrationId", registrationId,
                "registrationTicket", ticket, "businessId", businessId, "businessLabel", label));
    }

    public Outcome provisionStaff(UUID operationId, UUID businessId, String label, String email, String displayName, String role) {
        return call(HttpMethod.POST, "/internal/v1/staff-provisionings", Map.of("operationId", operationId, "businessId", businessId,
                "businessLabel", label, "email", email, "displayName", displayName, "role", role));
    }

    public Outcome activationCode(UUID userId, UUID businessId) {
        return call(HttpMethod.POST, "/internal/v1/staff/" + userId + "/activation-codes", Map.of("businessId", businessId));
    }

    public Outcome updateGrant(UUID operationId, UUID userId, UUID businessId, String role, String status, long expectedVersion) {
        return call(HttpMethod.PUT, "/internal/v1/grants/" + userId + "/" + businessId, Map.of("operationId", operationId,
                "role", role, "status", status, "expectedVersion", expectedVersion));
    }

    public Outcome updateLabel(UUID operationId, UUID businessId, String label) {
        return call(HttpMethod.PUT, "/internal/v1/business-labels/" + businessId, Map.of("operationId", operationId, "label", label));
    }

    public Outcome grants(UUID businessId) {
        return call(HttpMethod.GET, "/internal/v1/grants?businessId=" + businessId, null);
    }

    private Outcome call(HttpMethod method, String path, Object body) {
        try {
            RestClient.RequestBodySpec spec = rest.method(method).uri(properties.identityInternalUri() + path)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.token())
                    .accept(MediaType.APPLICATION_JSON);
            if (body != null) {
                spec.contentType(MediaType.APPLICATION_JSON).body(body);
            }
            return spec.exchange((request, response) -> {
                int status = response.getStatusCode().value();
                String text = new String(response.getBody().readAllBytes());
                JsonNode node = text.isBlank() ? json.createObjectNode() : json.readTree(text);
                if (status >= 200 && status < 300) {
                    return new Ok(node);
                }
                if (status == 401) {
                    tokens.invalidate();
                    return new Transient("IDENTITY_401");
                }
                if (status == 429 || status >= 500) {
                    return new Transient("IDENTITY_" + status);
                }
                return new Rejected(status, node.path("code").asString("HTTP_" + status));
            });
        } catch (ResourceAccessException e) {
            log.warn("Identity unreachable for {} {}: {}", method, path.replaceAll("\\?.*", ""), e.getMessage());
            return new Transient("IDENTITY_UNREACHABLE");
        } catch (RuntimeException e) {
            log.warn("Identity call failed for {} {}: {}", method, path.replaceAll("\\?.*", ""), e.toString());
            return new Transient("IDENTITY_ERROR");
        }
    }

    public static List<JsonNode> list(JsonNode array) {
        List<JsonNode> out = new java.util.ArrayList<>();
        array.forEach(out::add);
        return out;
    }
}
