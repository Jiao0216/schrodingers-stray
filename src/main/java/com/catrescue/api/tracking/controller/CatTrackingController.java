package com.catrescue.api.tracking.controller;

import com.catrescue.api.auth.service.JwtService;
import com.catrescue.api.dto.CatProfileAiGuidanceResponse;
import com.catrescue.api.security.data.DataAccessResolver;
import com.catrescue.api.security.data.DataAccessTier;
import com.catrescue.api.security.data.DataMaskingService;
import com.catrescue.api.service.AssessmentService;
import com.catrescue.api.tracking.dto.CatHistoryResponse;
import com.catrescue.api.tracking.dto.CatLastSeenResponse;
import com.catrescue.api.tracking.dto.CatLookupResponse;
import com.catrescue.api.tracking.dto.CatProfileResponse;
import com.catrescue.api.tracking.dto.HeatmapPointDto;
import com.catrescue.api.tracking.dto.HeatmapSampleResponse;
import com.catrescue.api.tracking.dto.HeatmapSightingResponse;
import com.catrescue.api.tracking.dto.CatMergeRequest;
import com.catrescue.api.tracking.dto.UniqueCatDto;
import com.catrescue.api.tracking.service.CatDeletionService;
import com.catrescue.api.tracking.service.CatIdentityService;
import com.catrescue.api.tracking.service.CatHeatmapService;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Read APIs for cat movement history (heatmap + last seen).
 * Coordinate precision and profile fields depend on {@link DataAccessTier} (see headers on {@link DataAccessResolver}).
 */
@RestController
@RequestMapping({"/api/v1/cats", "/cats", "/api/cats"})
public class CatTrackingController {

    private static final Logger log = LoggerFactory.getLogger(CatTrackingController.class);

    private final CatHeatmapService catHeatmapService;
    private final DataAccessResolver dataAccessResolver;
    private final DataMaskingService dataMaskingService;
    private final AssessmentService assessmentService;
    private final CatDeletionService catDeletionService;
    private final CatIdentityService catIdentityService;
    private final JwtService jwtService;

    public CatTrackingController(
            CatHeatmapService catHeatmapService,
            DataAccessResolver dataAccessResolver,
            DataMaskingService dataMaskingService,
            AssessmentService assessmentService,
            CatDeletionService catDeletionService,
            CatIdentityService catIdentityService,
            JwtService jwtService
    ) {
        this.catHeatmapService = catHeatmapService;
        this.dataAccessResolver = dataAccessResolver;
        this.dataMaskingService = dataMaskingService;
        this.assessmentService = assessmentService;
        this.catDeletionService = catDeletionService;
        this.catIdentityService = catIdentityService;
        this.jwtService = jwtService;
    }

    /** Individual cats: community records grouped by automatic photo matching and by manual merges. */
    @GetMapping
    public List<UniqueCatDto> uniqueCats(HttpServletRequest request) {
        return dataMaskingService.maskUniqueCats(catIdentityService.uniqueCats(), dataAccessResolver.resolve(request));
    }

    /**
     * A person says these community records show the same cat: merge the cats they belong to into one.
     * A merge deletes the newer cat rows and cannot be undone, so it needs a logged-in volunteer (JWT) or a data
     * token (institution or admin), never an anonymous visitor. Each merge is logged with who did it.
     */
    @PostMapping("/merge")
    public ResponseEntity<Map<String, Object>> merge(
            @RequestBody CatMergeRequest body,
            @RequestHeader(value = "Authorization", required = false) String authorization,
            HttpServletRequest request
    ) {
        DataAccessTier tier = dataAccessResolver.resolve(request);
        String actor = tier.name();
        if (tier == DataAccessTier.PUBLIC) {
            String raw = authorization == null ? "" : authorization.trim();
            Optional<Long> userId = raw.regionMatches(true, 0, "Bearer ", 0, 7)
                    ? jwtService.verify(raw.substring(7)) : Optional.empty();
            if (userId.isEmpty()) {
                return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of(
                        "success", false,
                        "error", "Log in as a volunteer to merge cats."
                ));
            }
            actor = "volunteer " + userId.get();
        }
        List<UUID> ids = body == null ? null : body.assessmentIds();
        Map<String, Object> result = catIdentityService.merge(ids);
        log.info("Cats merged by {}: records {} -> cat {} ({} records)",
                actor, ids, result.get("catId"), result.get("recordCount"));
        return ResponseEntity.ok(result);
    }

    /**
     * Nearby cats with archive (sightings in radius, last year). Used by station-lead AI lookup.
     */
    @GetMapping("/lookup")
    public CatLookupResponse lookupCats(
            @RequestParam double lat,
            @RequestParam double lng,
            @RequestParam(name = "radius", defaultValue = "100") double radiusMeters
    ) {
        double r = Math.min(Math.max(radiusMeters, 10.0), 5_000.0);
        return catHeatmapService.lookupNear(lat, lng, r);
    }

    /**
     * Recent sightings + public profile header for one cat (for “有档案吗” style questions).
     */
    @GetMapping("/{id}/history")
    public ResponseEntity<CatHistoryResponse> catHistory(
            @PathVariable("id") Long catId,
            @RequestParam(name = "limit", defaultValue = "20") int limit
    ) {
        return catHeatmapService.buildCatHistory(catId, limit)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping("/heatmap")
    public List<HeatmapSampleResponse> globalHeatmap(HttpServletRequest request) {
        DataAccessTier tier = dataAccessResolver.resolve(request);
        List<HeatmapSampleResponse> raw = catHeatmapService.buildGlobalHeatmap().points().stream()
                .map(this::toSample)
                .toList();
        return dataMaskingService.maskHeatmapPoints(raw, tier);
    }

    @GetMapping("/heatmap/sightings")
    public List<HeatmapSightingResponse> globalHeatmapSightings(HttpServletRequest request) {
        DataAccessTier tier = dataAccessResolver.resolve(request);
        List<HeatmapSightingResponse> raw = catHeatmapService.buildGlobalHeatmapSightings();
        return dataMaskingService.maskHeatmapSightings(raw, tier);
    }

    @GetMapping("/{id}/heatmap")
    public List<HeatmapSampleResponse> heatmap(@PathVariable("id") Long catId, HttpServletRequest request) {
        DataAccessTier tier = dataAccessResolver.resolve(request);
        List<HeatmapSampleResponse> raw = catHeatmapService.buildHeatmap(catId).points().stream()
                .map(this::toSample)
                .toList();
        return dataMaskingService.maskHeatmapPoints(raw, tier);
    }

    @GetMapping("/{id}/heatmap/sightings")
    public List<HeatmapSightingResponse> heatmapSightings(@PathVariable("id") Long catId, HttpServletRequest request) {
        DataAccessTier tier = dataAccessResolver.resolve(request);
        List<HeatmapSightingResponse> raw = catHeatmapService.buildHeatmapSightings(catId);
        return dataMaskingService.maskHeatmapSightings(raw, tier);
    }

    /**
     * Full profile for B/Admin and for the viewer's own contributions; otherwise a public summary.
     *
     * @param viewerUserId optional reporter/volunteer id — when it matches a contributor to this cat, full detail is returned.
     */
    @GetMapping("/{id}/profile")
    public ResponseEntity<CatProfileResponse> profile(
            @PathVariable("id") Long catId,
            @RequestParam(name = "viewerUserId", required = false) Long viewerUserId,
            HttpServletRequest request
    ) {
        DataAccessTier tier = dataAccessResolver.resolve(request);
        if (tier == DataAccessTier.ADMIN || tier == DataAccessTier.INSTITUTION) {
            return catHeatmapService.buildProfile(catId)
                    .map(ResponseEntity::ok)
                    .orElseGet(() -> ResponseEntity.notFound().build());
        }
        if (viewerUserId != null && catHeatmapService.userContributedToCat(catId, viewerUserId)) {
            return catHeatmapService.buildProfile(catId)
                    .map(ResponseEntity::ok)
                    .orElseGet(() -> ResponseEntity.notFound().build());
        }
        return catHeatmapService.buildPublicProfile(catId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * AI handling guidance from the nearest completed assessment (time/space match to sightings or last-seen).
     * Available whenever the cat archive exists; returns {@code 204} when no matching upload is found.
     */
    @GetMapping("/{id}/profile/ai-guidance")
    public ResponseEntity<CatProfileAiGuidanceResponse> profileAiGuidance(@PathVariable("id") Long catId) {
        if (catHeatmapService.buildPublicProfile(catId).isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return assessmentService.findAiGuidanceForCat(catId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/{id}/last-seen")
    public CatLastSeenResponse lastSeen(@PathVariable("id") Long catId, HttpServletRequest request) {
        DataAccessTier tier = dataAccessResolver.resolve(request);
        CatLastSeenResponse raw = catHeatmapService.buildLastSeen(catId);
        return dataMaskingService.maskLastSeen(raw, tier);
    }

    /**
     * Permanently removes this cat and related rows (sightings for this archive, pending suggestions,
     * feeding records, saved snapshots, volunteer notifications). Requires admin data token header.
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Map<String, Object>> deleteCat(@PathVariable("id") Long catId, HttpServletRequest request) {
        if (dataAccessResolver.resolve(request) != DataAccessTier.ADMIN) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "success", false,
                    "error", "Admin data token required (X-Cat-Rescue-Admin-Data-Token)."
            ));
        }
        Optional<Map<String, Object>> deleted = catDeletionService.deleteCat(catId);
        return deleted
                .map(ResponseEntity::ok)
                .orElseGet(() -> new ResponseEntity<>(null, HttpStatus.NOT_FOUND));
    }

    private HeatmapSampleResponse toSample(HeatmapPointDto p) {
        return new HeatmapSampleResponse(p.latitude(), p.longitude(), p.weight());
    }
}
