package com.growloop.business.api;

import com.growloop.business.api.Dtos.ActivationCode;
import com.growloop.business.api.Dtos.AddStaffRequest;
import com.growloop.business.api.Dtos.ChangeRoleRequest;
import com.growloop.business.api.Dtos.StaffMember;
import com.growloop.business.api.Dtos.StaffPage;
import com.growloop.business.service.StaffService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Staff directory of the caller's active business. */
@RestController
@RequestMapping("/api/v1/staff")
class StaffController {

    private final StaffService staff;

    StaffController(StaffService staff) {
        this.staff = staff;
    }

    @GetMapping
    StaffPage list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status) {
        return staff.list(page, size, status);
    }

    @PostMapping
    ResponseEntity<StaffMember> add(@RequestHeader(name = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody AddStaffRequest request) {
        StaffMember member = staff.add(key, request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).location(URI.create("/api/v1/staff/" + member.staffId())).body(member);
    }

    @GetMapping("/{staffId}")
    ResponseEntity<StaffMember> get(@PathVariable UUID staffId) {
        StaffMember member = staff.get(staffId);
        return ResponseEntity.ok().eTag(ETags.of(member.version())).body(member);
    }

    @PostMapping("/{staffId}/activation-code")
    ResponseEntity<ActivationCode> activationCode(@PathVariable UUID staffId) {
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store").body(staff.activationCode(staffId));
    }

    @PatchMapping("/{staffId}/role")
    ResponseEntity<StaffMember> role(@PathVariable UUID staffId, @RequestHeader(HttpHeaders.IF_MATCH) String ifMatch,
            @Valid @RequestBody ChangeRoleRequest request) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(staff.changeRole(staffId, ETags.parse(ifMatch), request.role()));
    }

    @PostMapping("/{staffId}/suspend")
    ResponseEntity<StaffMember> suspend(@PathVariable UUID staffId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(staff.suspend(staffId));
    }

    @PostMapping("/{staffId}/reactivate")
    ResponseEntity<StaffMember> reactivate(@PathVariable UUID staffId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(staff.reactivate(staffId));
    }
}
