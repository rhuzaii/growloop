package com.growloop.business.service;

import com.growloop.business.api.Dtos.Address;
import com.growloop.business.api.Dtos.BusinessProfile;
import com.growloop.business.api.Dtos.PublicBusiness;
import com.growloop.business.api.Dtos.UpdateBusinessRequest;
import com.growloop.business.config.BusinessProperties;
import com.growloop.business.persistence.BusinessEntity;
import com.growloop.business.persistence.BusinessRepository;
import com.growloop.business.persistence.IdentityOperationEntity;
import com.growloop.business.persistence.IdentityOperationRepository;
import com.growloop.business.service.Access.Caller;
import com.growloop.platform.web.ApiException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Business profile, join slug and status (04 §5, Phase 2 C1/C9). The business always comes from the token. */
@Service
public class BusinessProfileService {

    private final BusinessRepository businesses;
    private final IdentityOperationRepository operations;
    private final BusinessProperties properties;
    private final JsonMapper json;
    private final AuditLog audit;

    public BusinessProfileService(BusinessRepository businesses, IdentityOperationRepository operations,
            BusinessProperties properties, JsonMapper json, AuditLog audit) {
        this.businesses = businesses;
        this.operations = operations;
        this.properties = properties;
        this.json = json;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public PublicBusiness publicBySlug(String slug) {
        return businesses.findLiveBySlug(slug).filter(b -> "ACTIVE".equals(b.getStatus()))
                .map(b -> new PublicBusiness(b.getId(), b.getName(), b.getLogoUrl(), b.getJoinSlug(), "ACTIVE"))
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "BUSINESS_NOT_FOUND", "Business not found",
                        "No active business uses this link."));
    }

    @Transactional(readOnly = true)
    public BusinessProfile mine() {
        Caller caller = Access.require(Access.ANY_STAFF);
        return view(load(caller));
    }

    @Transactional
    public BusinessProfile update(long expectedVersion, UpdateBusinessRequest request) {
        Caller caller = Access.require(Access.OWNER_MANAGER);
        BusinessEntity b = loadForUpdate(caller, expectedVersion);
        boolean renamed = !b.getName().equals(request.name().trim());
        b.setName(request.name().trim());
        b.setDescription(request.description());
        b.setPhone(request.phone());
        Address a = request.address();
        b.setAddress(a == null ? null : a.line1(), a == null ? null : a.line2(), a == null ? null : a.city(),
                a == null ? null : a.state(), a == null ? null : a.postalCode(), a == null ? null : a.country());
        b.setLogoUrl(request.logoUrl());
        b.setOperatingHours(request.operatingHours());
        b.changed();
        if (renamed) {
            operations.save(new IdentityOperationEntity("UPDATE_LABEL", b.getId(), null, json.writeValueAsString(Map.of("label", b.getName()))).dueNow());
        }
        audit.record("STAFF", caller.userId(), b.getId(), "BUSINESS_PROFILE_UPDATED", "BUSINESS", b.getId(), null);
        return view(b);
    }

    @Transactional
    public BusinessProfile changeSlug(long expectedVersion, String slug) {
        Caller caller = Access.require(Access.OWNER);
        BusinessEntity b = loadForUpdate(caller, expectedVersion);
        if (!slug.equals(b.getJoinSlug())) {
            if (businesses.findLiveBySlug(slug).isPresent()) {
                throw new ApiException(HttpStatus.CONFLICT, "JOIN_SLUG_TAKEN", "Join slug taken", "This join link is already in use.");
            }
            b.setJoinSlug(slug);
            b.changed();
            audit.record("STAFF", caller.userId(), b.getId(), "BUSINESS_JOIN_SLUG_CHANGED", "BUSINESS", b.getId(), null);
        }
        return view(b);
    }

    @Transactional
    public BusinessProfile changeStatus(long expectedVersion, String status) {
        Caller caller = Access.require(Access.OWNER);
        BusinessEntity b = loadForUpdate(caller, expectedVersion);
        if (!"ACTIVE".equals(b.getStatus()) && !"INACTIVE".equals(b.getStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "BUSINESS_NOT_ACTIVE", "Business not active",
                    "The business registration has not completed.");
        }
        if (!status.equals(b.getStatus())) {
            b.setStatus(status);
            b.changed();
            audit.record("STAFF", caller.userId(), b.getId(), "BUSINESS_STATUS_CHANGED", "BUSINESS", b.getId(), status);
        }
        return view(b);
    }

    @Transactional(readOnly = true)
    public String joinUrl() {
        Caller caller = Access.require(Access.ANY_STAFF);
        return properties.customerPortalBaseUrl().replaceAll("/$", "") + "/join/" + load(caller).getJoinSlug();
    }

    private BusinessEntity load(Caller caller) {
        return businesses.findById(caller.businessId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Not found", "Business not found."));
    }

    private BusinessEntity loadForUpdate(Caller caller, long expectedVersion) {
        BusinessEntity b = load(caller);
        if (b.getVersion() != expectedVersion) {
            throw new ApiException(HttpStatus.PRECONDITION_FAILED, "PRECONDITION_FAILED", "Precondition failed",
                    "The business was changed by someone else; reload and retry.");
        }
        return b;
    }

    static BusinessProfile view(BusinessEntity b) {
        Address address = b.getAddressLine1() == null ? null : new Address(b.getAddressLine1(), b.getAddressLine2(),
                b.getAddressCity(), b.getAddressState(), b.getAddressPostal(), b.getAddressCountry());
        return new BusinessProfile(b.getId(), b.getBusinessCode(), b.getName(), b.getDescription(), b.getPhone(), address,
                b.getLogoUrl(), b.getOperatingHours(), b.getJoinSlug(), b.getStatus(), b.getVersion());
    }
}
