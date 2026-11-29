package com.growloop.rewards.api;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.rewards.api.Dtos.Page;
import com.growloop.rewards.api.Dtos.Reward;
import com.growloop.rewards.api.Dtos.RewardRequest;
import com.growloop.rewards.api.Dtos.RewardVersion;
import com.growloop.rewards.service.RewardService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Reward catalogue (contracts/rewards/openapi.yaml tag "catalogue"). Business users and customers get different views. */
@RestController
@Validated
class RewardController {

    private final RewardService rewards;

    RewardController(RewardService rewards) {
        this.rewards = rewards;
    }

    @GetMapping("/api/v1/rewards")
    Page<?> list(@RequestParam(required = false) @Nullable UUID businessId,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "DRAFT|ACTIVE|INACTIVE|ARCHIVED") String status,
            @RequestParam(required = false) @Nullable @Size(min = 2, max = 80) String q,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        GrowLoopPrincipal principal = GrowLoopPrincipal.require();
        return principal.isCustomer() ? rewards.listForCustomer(principal, businessId, page, size)
                : rewards.listForBusiness(principal, status, q, page, size);
    }

    @PostMapping("/api/v1/rewards")
    ResponseEntity<Reward> create(@Valid @RequestBody RewardRequest request) {
        Reward reward = rewards.create(GrowLoopPrincipal.require(), request);
        return ResponseEntity.created(URI.create("/api/v1/rewards/" + reward.rewardId())).header(HttpHeaders.ETAG, reward.etag()).body(reward);
    }

    @GetMapping("/api/v1/rewards/{rewardId}")
    ResponseEntity<?> get(@PathVariable UUID rewardId) {
        GrowLoopPrincipal principal = GrowLoopPrincipal.require();
        if (principal.isCustomer()) {
            return ResponseEntity.ok(rewards.getForCustomer(principal, rewardId));
        }
        Reward reward = rewards.getForBusiness(principal, rewardId);
        return ResponseEntity.ok().header(HttpHeaders.ETAG, reward.etag()).body(reward);
    }

    @PutMapping("/api/v1/rewards/{rewardId}")
    ResponseEntity<Reward> update(@PathVariable UUID rewardId, @Valid @RequestBody RewardRequest request,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) @Nullable String ifMatch) {
        Reward reward = rewards.update(GrowLoopPrincipal.require(), rewardId, request, ifMatch);
        return ResponseEntity.ok().header(HttpHeaders.ETAG, reward.etag()).body(reward);
    }

    @PostMapping("/api/v1/rewards/{rewardId}/activate")
    Reward activate(@PathVariable UUID rewardId) {
        return rewards.activate(GrowLoopPrincipal.require(), rewardId);
    }

    @PostMapping("/api/v1/rewards/{rewardId}/deactivate")
    Reward deactivate(@PathVariable UUID rewardId) {
        return rewards.deactivate(GrowLoopPrincipal.require(), rewardId);
    }

    @PostMapping("/api/v1/rewards/{rewardId}/archive")
    Reward archive(@PathVariable UUID rewardId) {
        return rewards.archive(GrowLoopPrincipal.require(), rewardId);
    }

    @GetMapping("/api/v1/rewards/{rewardId}/versions")
    List<RewardVersion> versions(@PathVariable UUID rewardId) {
        return rewards.versions(GrowLoopPrincipal.require(), rewardId);
    }
}
