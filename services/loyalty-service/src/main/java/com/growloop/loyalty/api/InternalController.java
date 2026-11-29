package com.growloop.loyalty.api;

import com.growloop.loyalty.domain.LoyaltyType;
import com.growloop.loyalty.service.HoldService;
import com.growloop.loyalty.service.HoldService.CreateHold;
import com.growloop.loyalty.service.HoldService.HoldResult;
import com.growloop.loyalty.service.HoldService.HoldRow;
import com.growloop.loyalty.service.ProgramService;
import com.growloop.platform.web.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal API for rewards-service (contracts/loyalty/openapi.yaml, tag "internal"; ADR-008). Service tokens only
 * (aud loyalty-service); never routed by the Gateway.
 */
@RestController
class InternalController {

    private final HoldService holds;
    private final ProgramService programs;

    InternalController(HoldService holds, ProgramService programs) {
        this.holds = holds;
        this.programs = programs;
    }

    record CreateHoldRequest(@NotNull UUID holdId, @NotNull UUID customerId, @NotNull UUID businessId, @NotNull LoyaltyType loyaltyType,
            @NotNull @Min(1) @Max(100000) Long amount) {
    }

    record Hold(UUID holdId, String status, UUID customerId, UUID businessId, UUID accountId, String loyaltyType, long amount,
            long availableBalanceAfter, @Nullable UUID ledgerEntryId, Instant createdAt, @Nullable Instant resolvedAt) {
    }

    record HoldStatusView(UUID holdId, String status, @Nullable Hold hold) {
    }

    record ActivatedProgramView(UUID businessId, UUID programId, String loyaltyType, String status, int rewardThreshold) {
    }

    @PostMapping("/internal/v1/loyalty/holds")
    ResponseEntity<Hold> create(@Valid @RequestBody CreateHoldRequest request) {
        HoldResult result = holds.create(new CreateHold(request.holdId(), request.customerId(), request.businessId(), request.loyaltyType(),
                request.amount()));
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(hold(result));
    }

    @GetMapping("/internal/v1/loyalty/holds/{holdId}")
    HoldStatusView get(@PathVariable UUID holdId) {
        return holds.get(holdId).map(InternalController::view).orElseGet(() -> new HoldStatusView(holdId, "NONE", null));
    }

    @PostMapping("/internal/v1/loyalty/holds/{holdId}/consume")
    Hold consume(@PathVariable UUID holdId) {
        return hold(holds.consume(holdId));
    }

    @PostMapping("/internal/v1/loyalty/holds/{holdId}/release")
    HoldStatusView release(@PathVariable UUID holdId) {
        return view(holds.release(holdId));
    }

    @GetMapping("/internal/v1/loyalty/programs/activated")
    ActivatedProgramView activatedProgram(@RequestParam UUID businessId) {
        ProgramService.ProgramRow program = programs.activatedProgram(businessId).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND,
                "NO_LOYALTY_PROGRAM", "No loyalty program", "This business has never activated a loyalty program."));
        return new ActivatedProgramView(businessId, program.id(), program.type().name(), program.status(),
                programs.version(program.currentVersionId()).rewardThreshold());
    }

    private static HoldStatusView view(HoldResult r) {
        return new HoldStatusView(r.hold().holdId(), r.hold().status(), r.hold().tombstone() ? null : hold(r));
    }

    private static Hold hold(HoldResult r) {
        HoldRow h = r.hold();
        return new Hold(h.holdId(), h.status(), h.customerId(), h.businessId(), h.accountId(), h.type().name(), h.amount(),
                r.availableBalanceAfter(), h.ledgerEntryId(), h.createdAt(), h.resolvedAt());
    }
}
