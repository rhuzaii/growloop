package com.growloop.customer.service;

import com.growloop.customer.config.CustomerProperties;
import com.growloop.platform.security.ServiceTokenProvider;
import com.growloop.platform.web.ApiException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read-only synchronous lookups needed at registration (ADR-003): the public business by join slug and the
 * verified mobile number from Identity (OI-1). Both run BEFORE the local transaction; failures write nothing.
 */
@Component
public class RemoteLookups {

    private static final Logger log = LoggerFactory.getLogger(RemoteLookups.class);

    public record PublicBusiness(UUID businessId, String name) {
    }

    private final RestClient business;
    private final RestClient identity;
    private final ServiceTokenProvider tokens;
    private final CustomerProperties properties;
    private final JsonMapper json;

    public RemoteLookups(RestClient businessRestClient, RestClient identityRestClient, ServiceTokenProvider identityServiceToken,
            CustomerProperties properties, JsonMapper json) {
        this.business = businessRestClient;
        this.identity = identityRestClient;
        this.tokens = identityServiceToken;
        this.properties = properties;
        this.json = json;
    }

    /** GET is safe to retry: one retry on transient failure. */
    public PublicBusiness businessBySlug(String slug) {
        for (int attempt = 1; ; attempt++) {
            try {
                return business.get().uri(properties.businessPublicUri() + "/api/v1/businesses/public/{slug}", slug)
                        .exchange((req, res) -> {
                            int status = res.getStatusCode().value();
                            if (status == 200) {
                                JsonNode body = json.readTree(res.getBody());
                                if (!"ACTIVE".equals(body.path("status").asString())) {
                                    throw notAccepting();
                                }
                                return new PublicBusiness(UUID.fromString(body.get("businessId").asString()), body.get("name").asString());
                            }
                            if (status == 404) {
                                throw new ApiException(HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Business not found",
                                        "No active business uses this link.");
                            }
                            throw new TransientLookupException("BUSINESS_" + status);
                        });
            } catch (ApiException e) {
                throw e;
            } catch (RuntimeException e) {
                if (attempt >= 2) {
                    log.warn("Business lookup unavailable: {}", e.toString());
                    throw unavailable("BUSINESS_UNAVAILABLE", "The café service is temporarily unavailable. Retry shortly.");
                }
            }
        }
    }

    /** Verified mobile number of the customer identity (scope identity.customer-contact). */
    public String verifiedMobile(UUID customerId) {
        try {
            return identity.get().uri(properties.identityInternalUri() + "/internal/v1/customer-identities/{id}/contact", customerId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokens.token())
                    .exchange((req, res) -> {
                        int status = res.getStatusCode().value();
                        if (status == 200) {
                            return json.readTree(res.getBody()).get("mobileNumber").asString();
                        }
                        if (status == 404 || status == 410) {
                            throw new ApiException(HttpStatus.FORBIDDEN, "CUSTOMER_IDENTITY_NOT_ACTIVE", "Identity not active",
                                    "This customer account is not active.");
                        }
                        if (status == 401) {
                            tokens.invalidate();
                        }
                        throw new TransientLookupException("IDENTITY_" + status);
                    });
        } catch (ApiException e) {
            throw e;
        } catch (RuntimeException e) {
            log.warn("Identity contact lookup unavailable: {}", e.toString());
            throw unavailable("IDENTITY_UNAVAILABLE", "The identity service is temporarily unavailable. Retry shortly.");
        }
    }

    private static ApiException notAccepting() {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "BUSINESS_NOT_ACCEPTING_MEMBERS", "Business not accepting members",
                "This café is not accepting new members.");
    }

    private static ApiException unavailable(String code, String detail) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, code, "Service unavailable", detail, true);
    }

    static final class TransientLookupException extends RuntimeException {
        TransientLookupException(String message) {
            super(message);
        }
    }
}
