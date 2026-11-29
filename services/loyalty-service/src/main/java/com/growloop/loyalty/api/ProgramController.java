package com.growloop.loyalty.api;

import com.growloop.loyalty.api.Dtos.PreviewRequest;
import com.growloop.loyalty.api.Dtos.PreviewResponse;
import com.growloop.loyalty.api.Dtos.Program;
import com.growloop.loyalty.api.Dtos.ProgramDetail;
import com.growloop.loyalty.api.Dtos.ProgramRequest;
import com.growloop.loyalty.api.Dtos.PublicProgram;
import com.growloop.loyalty.service.Access;
import com.growloop.loyalty.service.ProgramService;
import com.growloop.platform.security.GrowLoopPrincipal;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Loyalty program configuration (contracts/loyalty/openapi.yaml, tag "programs"). */
@RestController
class ProgramController {

    private final ProgramService programs;
    private final Access access;

    ProgramController(ProgramService programs, Access access) {
        this.programs = programs;
        this.access = access;
    }

    @GetMapping("/api/v1/loyalty/programs")
    List<Program> list() {
        return programs.list(GrowLoopPrincipal.require());
    }

    @PostMapping("/api/v1/loyalty/programs")
    ResponseEntity<ProgramDetail> create(@Valid @RequestBody ProgramRequest request) {
        ProgramDetail created = programs.create(GrowLoopPrincipal.require(), request);
        return ResponseEntity.created(URI.create("/api/v1/loyalty/programs/" + created.programId())).eTag(created.etag()).body(created);
    }

    @PostMapping("/api/v1/loyalty/programs/preview")
    PreviewResponse preview(@Valid @RequestBody PreviewRequest request) {
        return programs.preview(GrowLoopPrincipal.require(), request);
    }

    @GetMapping("/api/v1/loyalty/programs/active")
    PublicProgram active(@RequestParam(required = false) UUID businessId) {
        GrowLoopPrincipal principal = GrowLoopPrincipal.require();
        UUID business = principal.isCustomer() ? access.customerBusiness(principal, businessId) : access.businessUser(principal);
        return programs.active(business);
    }

    @GetMapping("/api/v1/loyalty/programs/{programId}")
    ResponseEntity<ProgramDetail> get(@PathVariable UUID programId) {
        ProgramDetail detail = programs.get(GrowLoopPrincipal.require(), programId);
        return ResponseEntity.ok().eTag(detail.etag()).body(detail);
    }

    @PutMapping("/api/v1/loyalty/programs/{programId}")
    ResponseEntity<ProgramDetail> update(@PathVariable UUID programId, @Valid @RequestBody ProgramRequest request,
            @RequestHeader(name = "If-Match", required = false) String ifMatch) {
        ProgramDetail detail = programs.update(GrowLoopPrincipal.require(), programId, request, ifMatch);
        return ResponseEntity.ok().eTag(detail.etag()).body(detail);
    }

    @DeleteMapping("/api/v1/loyalty/programs/{programId}")
    ResponseEntity<Void> delete(@PathVariable UUID programId) {
        programs.delete(GrowLoopPrincipal.require(), programId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/v1/loyalty/programs/{programId}/activate")
    ProgramDetail activate(@PathVariable UUID programId) {
        return programs.activate(GrowLoopPrincipal.require(), programId);
    }

    @PostMapping("/api/v1/loyalty/programs/{programId}/deactivate")
    ProgramDetail deactivate(@PathVariable UUID programId) {
        return programs.deactivate(GrowLoopPrincipal.require(), programId);
    }
}
