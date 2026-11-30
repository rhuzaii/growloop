package com.growloop.rewards.api;

import com.growloop.platform.security.GrowLoopPrincipal;
import com.growloop.rewards.api.Dtos.BusinessRedemption;
import com.growloop.rewards.api.Dtos.IssuedRedemption;
import com.growloop.rewards.api.Dtos.NotificationPage;
import com.growloop.rewards.api.Dtos.Page;
import com.growloop.rewards.api.Dtos.RedeemRequest;
import com.growloop.rewards.api.Dtos.RedeemResponse;
import com.growloop.rewards.api.Dtos.Redemption;
import com.growloop.rewards.api.Dtos.RewardsSummary;
import com.growloop.rewards.api.Dtos.Unlock;
import com.growloop.rewards.api.Dtos.VerifyRequest;
import com.growloop.rewards.api.Dtos.VerifyResponse;
import com.growloop.rewards.service.NotificationService;
import com.growloop.rewards.service.RecoveryWorker;
import com.growloop.rewards.service.RedemptionService;
import com.growloop.rewards.service.RedemptionService.Response;
import com.growloop.rewards.service.RewardsSummaryService;
import com.growloop.rewards.service.WalletService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Redemption, wallet, verification and notifications (contracts/rewards/openapi.yaml). No endpoint sets a status directly. */
@RestController
@Validated
class RedemptionController {

    private static final String REDEMPTION_STATUS = "RESERVING|ISSUED|REDEEMING|REDEEMED|RELEASING|EXPIRED|CANCELLED|FAILED|NEEDS_REVIEW";

    private final RedemptionService redemptions;
    private final WalletService wallet;
    private final NotificationService notifications;
    private final RecoveryWorker recovery;
    private final RewardsSummaryService summaries;

    RedemptionController(RedemptionService redemptions, WalletService wallet, NotificationService notifications, RecoveryWorker recovery,
            RewardsSummaryService summaries) {
        this.redemptions = redemptions;
        this.wallet = wallet;
        this.notifications = notifications;
        this.recovery = recovery;
        this.summaries = summaries;
    }

    // ------------------------------------------------------------------ customer

    @PostMapping("/api/v1/rewards/{rewardId}/redemptions")
    ResponseEntity<?> request(@PathVariable UUID rewardId, @RequestHeader(value = "Idempotency-Key", required = false) @Nullable String key) {
        return respond(redemptions.request(GrowLoopPrincipal.require(), rewardId, key));
    }

    @GetMapping("/api/v1/rewards/me/unlocks")
    Page<Unlock> unlocks(@RequestParam(required = false) @Nullable UUID businessId,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "AVAILABLE|IN_REDEMPTION|REDEEMED|LAPSED|EXPIRED") String status,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return wallet.unlocks(GrowLoopPrincipal.require(), businessId, status, page, size);
    }

    @GetMapping("/api/v1/rewards/me/redemptions")
    Page<Redemption> myRedemptions(@RequestParam(required = false) @Nullable UUID businessId,
            @RequestParam(required = false) @Nullable @Pattern(regexp = REDEMPTION_STATUS) String status,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return redemptions.myRedemptions(GrowLoopPrincipal.require(), businessId, status, page, size);
    }

    @GetMapping("/api/v1/rewards/me/redemptions/{redemptionId}")
    Redemption myRedemption(@PathVariable UUID redemptionId) {
        return redemptions.myRedemption(GrowLoopPrincipal.require(), redemptionId);
    }

    @PostMapping("/api/v1/rewards/me/redemptions/{redemptionId}/code")
    IssuedRedemption reissue(@PathVariable UUID redemptionId) {
        return redemptions.reissueCode(GrowLoopPrincipal.require(), redemptionId);
    }

    @PostMapping("/api/v1/rewards/me/redemptions/{redemptionId}/cancel")
    Redemption cancel(@PathVariable UUID redemptionId) {
        return redemptions.cancel(GrowLoopPrincipal.require(), redemptionId, recovery);
    }

    @GetMapping("/api/v1/rewards/me/notifications")
    NotificationPage notifications(@RequestParam(defaultValue = "false") boolean unreadOnly, @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return notifications.list(GrowLoopPrincipal.require(), unreadOnly, page, size);
    }

    @PostMapping("/api/v1/rewards/me/notifications/{notificationId}/read")
    ResponseEntity<Void> read(@PathVariable UUID notificationId) {
        notifications.markRead(GrowLoopPrincipal.require(), notificationId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/v1/rewards/me/notifications/read-all")
    ResponseEntity<Void> readAll() {
        notifications.markAllRead(GrowLoopPrincipal.require());
        return ResponseEntity.noContent().build();
    }

    // ------------------------------------------------------------------ staff

    @PostMapping("/api/v1/rewards/redemptions/verify")
    VerifyResponse verify(@Valid @RequestBody VerifyRequest request) {
        return redemptions.verify(GrowLoopPrincipal.require(), request.code());
    }

    @PostMapping("/api/v1/rewards/redemptions/{redemptionId}/redeem")
    ResponseEntity<?> redeem(@PathVariable UUID redemptionId, @Valid @RequestBody RedeemRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) @Nullable String key) {
        Response<RedeemResponse> response = redemptions.redeem(GrowLoopPrincipal.require(), redemptionId, request.verificationToken(), key, recovery);
        return respond(response);
    }

    @GetMapping("/api/v1/rewards/summary")
    RewardsSummary summary() {
        return summaries.summary(GrowLoopPrincipal.require());
    }

    @GetMapping("/api/v1/rewards/redemptions/{redemptionId}")
    BusinessRedemption businessRedemption(@PathVariable UUID redemptionId) {
        return redemptions.businessRedemption(GrowLoopPrincipal.require(), redemptionId);
    }

    @GetMapping("/api/v1/rewards/redemptions")
    Page<BusinessRedemption> businessRedemptions(@RequestParam(required = false) @Nullable @Pattern(regexp = REDEMPTION_STATUS) String status,
            @RequestParam(required = false) @Nullable UUID rewardId, @RequestParam(required = false) @Nullable UUID customerId,
            @RequestParam(required = false) @Nullable Instant from, @RequestParam(required = false) @Nullable Instant to,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return redemptions.businessRedemptions(GrowLoopPrincipal.require(), status, rewardId, customerId, from, to, page, size);
    }

    private static ResponseEntity<?> respond(Response<?> response) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
        if (response.replayed()) {
            builder.header("Idempotent-Replayed", "true");
        }
        return builder.body(response.body());
    }
}
