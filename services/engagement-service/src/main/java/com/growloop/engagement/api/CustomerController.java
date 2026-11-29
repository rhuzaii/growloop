package com.growloop.engagement.api;

import com.growloop.engagement.api.Dtos.Achievement;
import com.growloop.engagement.api.Dtos.MyBadge;
import com.growloop.engagement.api.Dtos.MyChallenge;
import com.growloop.engagement.api.Dtos.MyEngagement;
import com.growloop.engagement.api.Dtos.MyMission;
import com.growloop.engagement.api.Dtos.MyStreak;
import com.growloop.engagement.api.Dtos.Page;
import com.growloop.engagement.service.CustomerEngagementService;
import com.growloop.engagement.service.CustomerEngagementService.Joined;
import com.growloop.platform.security.GrowLoopPrincipal;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The calling customer's engagement (contracts/engagement/openapi.yaml tag "customer"). Joining is the only write. */
@RestController
@Validated
class CustomerController {

    private final CustomerEngagementService engagement;

    CustomerController(CustomerEngagementService engagement) {
        this.engagement = engagement;
    }

    @GetMapping("/api/v1/engagement/me")
    MyEngagement me(@RequestParam(required = false) @Nullable UUID businessId) {
        return engagement.dashboard(GrowLoopPrincipal.require(), businessId);
    }

    @GetMapping("/api/v1/engagement/me/missions")
    List<MyMission> missions(@RequestParam(required = false) @Nullable UUID businessId,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "AVAILABLE|COMPLETED") String view) {
        return engagement.missions(GrowLoopPrincipal.require(), businessId, view);
    }

    @GetMapping("/api/v1/engagement/me/missions/{missionId}")
    MyMission mission(@PathVariable UUID missionId) {
        return engagement.mission(GrowLoopPrincipal.require(), missionId);
    }

    @PostMapping("/api/v1/engagement/me/missions/{missionId}/join")
    ResponseEntity<MyMission> join(@PathVariable UUID missionId) {
        Joined<MyMission> j = engagement.join(GrowLoopPrincipal.require(), missionId);
        return ResponseEntity.status(j.created() ? HttpStatus.CREATED : HttpStatus.OK).body(j.body());
    }

    @GetMapping("/api/v1/engagement/me/challenges")
    List<MyChallenge> challenges(@RequestParam(required = false) @Nullable UUID businessId) {
        return engagement.challenges(GrowLoopPrincipal.require(), businessId);
    }

    @PostMapping("/api/v1/engagement/me/challenges/{challengeId}/join")
    ResponseEntity<MyChallenge> joinChallenge(@PathVariable UUID challengeId) {
        Joined<MyChallenge> j = engagement.joinChallenge(GrowLoopPrincipal.require(), challengeId);
        return ResponseEntity.status(j.created() ? HttpStatus.CREATED : HttpStatus.OK).body(j.body());
    }

    @GetMapping("/api/v1/engagement/me/streak")
    MyStreak streak(@RequestParam(required = false) @Nullable UUID businessId) {
        return engagement.streak(GrowLoopPrincipal.require(), businessId);
    }

    @GetMapping("/api/v1/engagement/me/badges")
    List<MyBadge> badges(@RequestParam(required = false) @Nullable UUID businessId) {
        return engagement.badges(GrowLoopPrincipal.require(), businessId);
    }

    @GetMapping("/api/v1/engagement/me/achievements")
    Page<Achievement> achievements(@RequestParam(required = false) @Nullable UUID businessId, @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return engagement.achievements(GrowLoopPrincipal.require(), businessId, page, size);
    }
}
