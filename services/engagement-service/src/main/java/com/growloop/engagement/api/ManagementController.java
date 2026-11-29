package com.growloop.engagement.api;

import com.growloop.engagement.api.Dtos.Achievement;
import com.growloop.engagement.api.Dtos.Badge;
import com.growloop.engagement.api.Dtos.BadgeRequest;
import com.growloop.engagement.api.Dtos.Challenge;
import com.growloop.engagement.api.Dtos.ChallengeRequest;
import com.growloop.engagement.api.Dtos.Mission;
import com.growloop.engagement.api.Dtos.MissionRequest;
import com.growloop.engagement.api.Dtos.Page;
import com.growloop.engagement.api.Dtos.Participant;
import com.growloop.engagement.api.Dtos.Settings;
import com.growloop.engagement.api.Dtos.SettingsRequest;
import com.growloop.engagement.api.Dtos.StreakPage;
import com.growloop.engagement.api.Dtos.Summary;
import com.growloop.engagement.service.BadgeService;
import com.growloop.engagement.service.ChallengeService;
import com.growloop.engagement.service.InsightsService;
import com.growloop.engagement.service.MissionService;
import com.growloop.engagement.service.SettingsService;
import com.growloop.platform.security.GrowLoopPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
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

/** Business-side engagement API (contracts/engagement/openapi.yaml: settings, missions, challenges, badges, insights). */
@RestController
@Validated
class ManagementController {

    private final SettingsService settings;
    private final MissionService missions;
    private final ChallengeService challenges;
    private final BadgeService badges;
    private final InsightsService insights;

    ManagementController(SettingsService settings, MissionService missions, ChallengeService challenges, BadgeService badges, InsightsService insights) {
        this.settings = settings;
        this.missions = missions;
        this.challenges = challenges;
        this.badges = badges;
        this.insights = insights;
    }

    @GetMapping("/api/v1/engagement/settings")
    ResponseEntity<Settings> settings() {
        Settings s = settings.get(GrowLoopPrincipal.require());
        return ResponseEntity.ok().header(HttpHeaders.ETAG, s.etag()).body(s);
    }

    @PutMapping("/api/v1/engagement/settings")
    Settings updateSettings(@Valid @RequestBody SettingsRequest request, @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) @Nullable String ifMatch) {
        return settings.update(GrowLoopPrincipal.require(), request, ifMatch);
    }

    // ------------------------------------------------------------------ missions

    @GetMapping("/api/v1/engagement/missions")
    Page<Mission> missions(@RequestParam(required = false) @Nullable @Pattern(regexp = "DRAFT|ACTIVE|PAUSED|ENDED|ARCHIVED") String status,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return missions.list(GrowLoopPrincipal.require(), status, page, size);
    }

    @PostMapping("/api/v1/engagement/missions")
    ResponseEntity<Mission> createMission(@Valid @RequestBody MissionRequest request) {
        Mission m = missions.create(GrowLoopPrincipal.require(), request);
        return ResponseEntity.created(URI.create("/api/v1/engagement/missions/" + m.missionId())).header(HttpHeaders.ETAG, m.etag()).body(m);
    }

    @GetMapping("/api/v1/engagement/missions/{missionId}")
    ResponseEntity<Mission> mission(@PathVariable UUID missionId) {
        Mission m = missions.get(GrowLoopPrincipal.require(), missionId);
        return ResponseEntity.ok().header(HttpHeaders.ETAG, m.etag()).body(m);
    }

    @PutMapping("/api/v1/engagement/missions/{missionId}")
    ResponseEntity<Mission> updateMission(@PathVariable UUID missionId, @Valid @RequestBody MissionRequest request,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) @Nullable String ifMatch) {
        Mission m = missions.update(GrowLoopPrincipal.require(), missionId, request, ifMatch);
        return ResponseEntity.ok().header(HttpHeaders.ETAG, m.etag()).body(m);
    }

    @PostMapping("/api/v1/engagement/missions/{missionId}/{action:activate|pause|end|archive}")
    Mission missionAction(@PathVariable UUID missionId, @PathVariable String action) {
        return missions.changeStatus(GrowLoopPrincipal.require(), missionId, action);
    }

    @GetMapping("/api/v1/engagement/missions/{missionId}/participants")
    Page<Participant> missionParticipants(@PathVariable UUID missionId,
            @RequestParam(required = false) @Nullable @Pattern(regexp = "IN_PROGRESS|COMPLETED") String status,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return missions.participants(GrowLoopPrincipal.require(), missionId, status, page, size);
    }

    // ------------------------------------------------------------------ challenges

    @GetMapping("/api/v1/engagement/challenges")
    Page<Challenge> challenges(@RequestParam(required = false) @Nullable @Pattern(regexp = "DRAFT|ACTIVE|ENDED|ARCHIVED") String status,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return challenges.list(GrowLoopPrincipal.require(), status, page, size);
    }

    @PostMapping("/api/v1/engagement/challenges")
    ResponseEntity<Challenge> createChallenge(@Valid @RequestBody ChallengeRequest request) {
        Challenge c = challenges.create(GrowLoopPrincipal.require(), request);
        return ResponseEntity.created(URI.create("/api/v1/engagement/challenges/" + c.challengeId())).header(HttpHeaders.ETAG, c.etag()).body(c);
    }

    @GetMapping("/api/v1/engagement/challenges/{challengeId}")
    ResponseEntity<Challenge> challenge(@PathVariable UUID challengeId) {
        Challenge c = challenges.get(GrowLoopPrincipal.require(), challengeId);
        return ResponseEntity.ok().header(HttpHeaders.ETAG, c.etag()).body(c);
    }

    @PutMapping("/api/v1/engagement/challenges/{challengeId}")
    Challenge updateChallenge(@PathVariable UUID challengeId, @Valid @RequestBody ChallengeRequest request,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) @Nullable String ifMatch) {
        return challenges.update(GrowLoopPrincipal.require(), challengeId, request, ifMatch);
    }

    @PostMapping("/api/v1/engagement/challenges/{challengeId}/{action:activate|end|archive}")
    Challenge challengeAction(@PathVariable UUID challengeId, @PathVariable String action) {
        return challenges.changeStatus(GrowLoopPrincipal.require(), challengeId, action);
    }

    @GetMapping("/api/v1/engagement/challenges/{challengeId}/participants")
    Page<Participant> challengeParticipants(@PathVariable UUID challengeId, @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return challenges.participants(GrowLoopPrincipal.require(), challengeId, page, size);
    }

    // ------------------------------------------------------------------ badges and insights

    @GetMapping("/api/v1/engagement/badges")
    List<Badge> badges(@RequestParam(required = false) @Nullable @Pattern(regexp = "DRAFT|ACTIVE|INACTIVE") String status) {
        return badges.list(GrowLoopPrincipal.require(), status);
    }

    @PostMapping("/api/v1/engagement/badges")
    ResponseEntity<Badge> createBadge(@Valid @RequestBody BadgeRequest request) {
        Badge b = badges.create(GrowLoopPrincipal.require(), request);
        return ResponseEntity.created(URI.create("/api/v1/engagement/badges/" + b.badgeId())).header(HttpHeaders.ETAG, b.etag()).body(b);
    }

    @GetMapping("/api/v1/engagement/badges/{badgeId}")
    ResponseEntity<Badge> badge(@PathVariable UUID badgeId) {
        Badge b = badges.get(GrowLoopPrincipal.require(), badgeId);
        return ResponseEntity.ok().header(HttpHeaders.ETAG, b.etag()).body(b);
    }

    @PutMapping("/api/v1/engagement/badges/{badgeId}")
    Badge updateBadge(@PathVariable UUID badgeId, @Valid @RequestBody BadgeRequest request,
            @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) @Nullable String ifMatch) {
        return badges.update(GrowLoopPrincipal.require(), badgeId, request, ifMatch);
    }

    @PostMapping("/api/v1/engagement/badges/{badgeId}/{action:activate|deactivate}")
    Badge badgeAction(@PathVariable UUID badgeId, @PathVariable String action) {
        return badges.changeStatus(GrowLoopPrincipal.require(), badgeId, action);
    }

    @GetMapping("/api/v1/engagement/badges/{badgeId}/unlocks")
    Page<Achievement> badgeUnlocks(@PathVariable UUID badgeId, @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return badges.unlocks(GrowLoopPrincipal.require(), badgeId, page, size);
    }

    @GetMapping("/api/v1/engagement/streaks")
    StreakPage streaks(@RequestParam(required = false) @Nullable @Pattern(regexp = "ACTIVE|BROKEN|NONE") String status,
            @RequestParam(defaultValue = "0") @Min(0) int page, @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return insights.streaks(GrowLoopPrincipal.require(), status, page, size);
    }

    @GetMapping("/api/v1/engagement/summary")
    Summary summary() {
        return insights.summary(GrowLoopPrincipal.require());
    }
}
