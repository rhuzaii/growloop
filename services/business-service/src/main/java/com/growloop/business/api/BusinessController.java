package com.growloop.business.api;

import com.growloop.business.api.Dtos.BusinessProfile;
import com.growloop.business.api.Dtos.BusinessStatusRequest;
import com.growloop.business.api.Dtos.JoinLink;
import com.growloop.business.api.Dtos.JoinSlugRequest;
import com.growloop.business.api.Dtos.UpdateBusinessRequest;
import com.growloop.business.service.BusinessProfileService;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's active business (business-scoped staff token). */
@RestController
@RequestMapping("/api/v1/businesses/me")
class BusinessController {

    private final BusinessProfileService profiles;

    BusinessController(BusinessProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping
    ResponseEntity<BusinessProfile> get() {
        return withEtag(profiles.mine());
    }

    @PutMapping
    ResponseEntity<BusinessProfile> update(@RequestHeader(HttpHeaders.IF_MATCH) String ifMatch,
            @Valid @RequestBody UpdateBusinessRequest request) {
        return withEtag(profiles.update(ETags.parse(ifMatch), request));
    }

    @PatchMapping("/join-slug")
    ResponseEntity<BusinessProfile> joinSlug(@RequestHeader(HttpHeaders.IF_MATCH) String ifMatch,
            @Valid @RequestBody JoinSlugRequest request) {
        return withEtag(profiles.changeSlug(ETags.parse(ifMatch), request.joinSlug()));
    }

    @PatchMapping("/status")
    ResponseEntity<BusinessProfile> status(@RequestHeader(HttpHeaders.IF_MATCH) String ifMatch,
            @Valid @RequestBody BusinessStatusRequest request) {
        return withEtag(profiles.changeStatus(ETags.parse(ifMatch), request.status()));
    }

    @GetMapping("/qr")
    JoinLink qr() {
        return new JoinLink(profiles.joinUrl());
    }

    private static ResponseEntity<BusinessProfile> withEtag(BusinessProfile profile) {
        return ResponseEntity.ok().eTag(ETags.of(profile.version())).body(profile);
    }
}
