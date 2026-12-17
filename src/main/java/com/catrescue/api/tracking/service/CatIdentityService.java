package com.catrescue.api.tracking.service;

import com.catrescue.api.dto.AssessmentListItemDto;
import com.catrescue.api.persistence.AssessmentEntity;
import com.catrescue.api.persistence.AssessmentJpaRepository;
import com.catrescue.api.service.AssessmentService;
import com.catrescue.api.tracking.dto.UniqueCatDto;
import com.catrescue.api.tracking.dto.UniqueCatRecordDto;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Which community records show the same individual cat, and merging them when a person says they do.
 * <p>
 * Two records are the same cat when they share an identity cluster (set by a manual merge) or their photos were
 * matched to the same cat archive (the automatic photo + feature matching on upload). A manual merge joins both:
 * every record gets one identity cluster, and all cat archives involved are folded into the oldest one, so later
 * photos of this cat match the merged archive.
 */
@Service
public class CatIdentityService {

    static final String TNR_VERIFIED = "TNR_VERIFIED";
    static final String LIKELY_INTACT = "LIKELY_INTACT";
    static final String UNKNOWN = "UNKNOWN";

    private final AssessmentService assessmentService;
    private final AssessmentJpaRepository assessmentJpaRepository;
    private final JdbcTemplate jdbc;

    public CatIdentityService(
            AssessmentService assessmentService,
            AssessmentJpaRepository assessmentJpaRepository,
            JdbcTemplate jdbc
    ) {
        this.assessmentService = assessmentService;
        this.assessmentJpaRepository = assessmentJpaRepository;
        this.jdbc = jdbc;
    }

    /** Every individual cat, most recently seen first. */
    public List<UniqueCatDto> uniqueCats() {
        return group(assessmentService.listCommunityAssessments()).stream()
                .map(CatIdentityService::toUniqueCat)
                .toList();
    }

    /**
     * Records the same person identified as one cat. Merges the whole cats they belong to (not only the picked
     * records). Throws {@link IllegalArgumentException} for unknown records or records that are already one cat.
     */
    @Transactional
    public Map<String, Object> merge(List<UUID> assessmentIds) {
        Set<UUID> wanted = assessmentIds == null ? Set.of() : new HashSet<>(assessmentIds);
        wanted.remove(null);
        if (wanted.size() < 2) {
            throw new IllegalArgumentException("Pick at least two records to merge.");
        }
        List<List<AssessmentListItemDto>> chosen = new ArrayList<>();
        Set<UUID> found = new HashSet<>();
        for (List<AssessmentListItemDto> cat : group(assessmentService.listCommunityAssessments())) {
            boolean picked = false;
            for (AssessmentListItemDto r : cat) {
                if (wanted.contains(r.id())) {
                    found.add(r.id());
                    picked = true;
                }
            }
            if (picked) {
                chosen.add(cat);
            }
        }
        if (!found.containsAll(wanted)) {
            throw new IllegalArgumentException("Some records were not found; refresh the page and try again.");
        }
        if (chosen.size() < 2) {
            throw new IllegalArgumentException("These records are already the same cat.");
        }

        List<AssessmentListItemDto> members = chosen.stream().flatMap(List::stream).toList();
        List<Long> catIds = members.stream().map(AssessmentListItemDto::catId)
                .filter(Objects::nonNull).distinct().sorted().toList();
        Long target = catIds.isEmpty() ? null : catIds.get(0);
        for (Long source : catIds.subList(Math.min(1, catIds.size()), catIds.size())) {
            mergeCatInto(source, target);
        }

        List<AssessmentEntity> entities = assessmentJpaRepository.findAllById(
                members.stream().map(AssessmentListItemDto::id).toList());
        if (target != null) {
            for (AssessmentEntity e : entities) {
                if (e.getTrackingSightingId() != null) {
                    // A sighting still waiting for review (or never matched) now belongs to this cat.
                    jdbc.update("UPDATE sightings SET cat_id = ?, suggested_cat_id = NULL, "
                                    + "dedup_status = 'CONFIRMED_DUPLICATE', dedup_reason = ?, updated_at = ? "
                                    + "WHERE id = ? AND cat_id IS NULL",
                            target, "Identified as the same cat by a person", Timestamp.from(Instant.now()),
                            e.getTrackingSightingId());
                }
            }
            refreshSeen(target);
        }
        AssessmentEntity oldest = entities.stream()
                .min(Comparator.comparing(AssessmentEntity::getCreatedAt))
                .orElseThrow();
        UUID cluster = oldest.getIdentityClusterId() != null ? oldest.getIdentityClusterId() : oldest.getId();
        entities.forEach(e -> e.setIdentityClusterId(cluster));
        assessmentJpaRepository.saveAll(entities);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", true);
        body.put("key", cluster.toString());
        body.put("catId", target);
        body.put("recordCount", members.size());
        body.put("mergedCatIds", catIds.size() > 1 ? catIds.subList(1, catIds.size()) : List.of());
        return body;
    }

    /**
     * Records grouped into cats (same identity cluster or same cat archive). Input and output are newest first:
     * each group keeps the input order, and groups are ordered by their newest record.
     */
    static List<List<AssessmentListItemDto>> group(List<AssessmentListItemDto> rows) {
        int[] parent = new int[rows.size()];
        for (int i = 0; i < parent.length; i++) {
            parent[i] = i;
        }
        Map<String, Integer> firstWithKey = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            AssessmentListItemDto r = rows.get(i);
            List<String> keys = new ArrayList<>(2);
            keys.add("cluster:" + (r.identityClusterId() != null ? r.identityClusterId() : r.id()));
            if (r.catId() != null) {
                keys.add("cat:" + r.catId());
            }
            for (String k : keys) {
                Integer j = firstWithKey.putIfAbsent(k, i);
                if (j != null) {
                    parent[find(parent, i)] = find(parent, j);
                }
            }
        }
        Map<Integer, List<AssessmentListItemDto>> byRoot = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            byRoot.computeIfAbsent(find(parent, i), x -> new ArrayList<>()).add(rows.get(i));
        }
        return new ArrayList<>(byRoot.values());
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    static UniqueCatDto toUniqueCat(List<AssessmentListItemDto> records) {
        AssessmentListItemDto oldest = records.get(records.size() - 1);
        List<Long> catIds = records.stream().map(AssessmentListItemDto::catId).filter(Objects::nonNull)
                .distinct().sorted().toList();
        Long catId = catIds.isEmpty() ? null : catIds.get(0);
        String address = records.stream().map(AssessmentListItemDto::addressText)
                .filter(a -> a != null && !a.isBlank()).findFirst().orElse(null);
        String image = records.stream().map(AssessmentListItemDto::imageUrl)
                .filter(Objects::nonNull).findFirst().orElse(null);
        return new UniqueCatDto(
                String.valueOf(oldest.identityClusterId() != null ? oldest.identityClusterId() : oldest.id()),
                catId,
                catIds,
                sterilization(records),
                address,
                image,
                records.size(),
                oldest.createdAt(),
                records.get(0).createdAt(),
                records.stream().map(r -> new UniqueCatRecordDto(
                        r.id(), r.imageUrl(), r.addressText(), r.neuteredStatus(), r.createdAt())).toList()
        );
    }

    /** An ear tip seen once stays: any sterilized record wins over records that did not show it. */
    static String sterilization(List<AssessmentListItemDto> records) {
        if (records.stream().anyMatch(r -> TNR_VERIFIED.equals(r.neuteredStatus()))) {
            return TNR_VERIFIED;
        }
        if (records.stream().anyMatch(r -> LIKELY_INTACT.equals(r.neuteredStatus()))) {
            return LIKELY_INTACT;
        }
        return UNKNOWN;
    }

    /** Moves everything that points at cat {@code source} to {@code target}, then deletes {@code source}. */
    private void mergeCatInto(long source, long target) {
        jdbc.update("UPDATE sightings SET cat_id = ? WHERE cat_id = ?", target, source);
        jdbc.update("UPDATE sightings SET suggested_cat_id = ? WHERE suggested_cat_id = ?", target, source);
        jdbc.update("UPDATE feeding_records SET cat_id = ? WHERE cat_id = ?", target, source);
        jdbc.update("UPDATE volunteer_notifications SET related_cat_id = ? WHERE related_cat_id = ?", target, source);
        jdbc.update("UPDATE cat_match_feedback SET matched_cat_id = ? WHERE matched_cat_id = ?", target, source);
        // One saved entry per volunteer and cat: drop the source's copy where the volunteer saved both.
        List<Long> savedBoth = jdbc.queryForList(
                "SELECT s.id FROM volunteer_saved_cats s JOIN volunteer_saved_cats t "
                        + "ON s.user_id = t.user_id AND t.cat_id = ? WHERE s.cat_id = ?",
                Long.class, target, source);
        for (Long id : savedBoth) {
            jdbc.update("DELETE FROM volunteer_saved_cats WHERE id = ?", id);
        }
        jdbc.update("UPDATE volunteer_saved_cats SET cat_id = ? WHERE cat_id = ?", target, source);

        String cols = "display_name, coat_color, pattern_type, body_size, special_features, sterilization_status, "
                + "sterilization_confidence, ear_tipped, created_by_user_id, first_seen_at, last_seen_at, "
                + "last_seen_lat, last_seen_lng";
        List<Map<String, Object>> src = jdbc.queryForList("SELECT " + cols + " FROM cats WHERE id = ?", source);
        List<Map<String, Object>> tgt = jdbc.queryForList("SELECT " + cols + " FROM cats WHERE id = ?", target);
        if (!src.isEmpty() && !tgt.isEmpty()) {
            Map<String, Object> s = src.get(0);
            Map<String, Object> t = tgt.get(0);
            boolean sourceSeenLater = later(s.get("last_seen_at"), t.get("last_seen_at"));
            String status = mergedSterilization(s, t);
            // Keep the confidence of the cat whose status won; none when the status came from an ear tip alone.
            Object confidence = status.equals(String.valueOf(t.get("sterilization_status"))) ? t.get("sterilization_confidence")
                    : status.equals(String.valueOf(s.get("sterilization_status"))) ? s.get("sterilization_confidence") : null;
            jdbc.update("UPDATE cats SET display_name = ?, coat_color = ?, pattern_type = ?, body_size = ?, "
                            + "special_features = ?, sterilization_status = ?, sterilization_confidence = ?, "
                            + "ear_tipped = ?, created_by_user_id = ?, first_seen_at = ?, last_seen_at = ?, "
                            + "last_seen_lat = ?, last_seen_lng = ?, updated_at = ? WHERE id = ?",
                    firstNonNull(t, s, "display_name"),
                    firstNonNull(t, s, "coat_color"),
                    firstNonNull(t, s, "pattern_type"),
                    firstNonNull(t, s, "body_size"),
                    firstNonNull(t, s, "special_features"),
                    status,
                    confidence,
                    "LIKELY_STERILIZED".equals(status),
                    firstNonNull(t, s, "created_by_user_id"),
                    later(t.get("first_seen_at"), s.get("first_seen_at")) ? s.get("first_seen_at") : t.get("first_seen_at"),
                    (sourceSeenLater ? s : t).get("last_seen_at"),
                    (sourceSeenLater ? s : t).get("last_seen_lat"),
                    (sourceSeenLater ? s : t).get("last_seen_lng"),
                    Timestamp.from(Instant.now()),
                    target);
        }
        jdbc.update("DELETE FROM cats WHERE id = ?", source);
    }

    /**
     * Same rule as {@link #sterilization}: an ear tip or sterilization seen on either cat wins, then "not sterilized",
     * then unknown. Status and {@code ear_tipped} are set together so the merged cat never says both.
     */
    static String mergedSterilization(Map<String, Object> a, Map<String, Object> b) {
        boolean sterilized = truthy(a.get("ear_tipped")) || truthy(b.get("ear_tipped"))
                || "LIKELY_STERILIZED".equals(String.valueOf(a.get("sterilization_status")))
                || "LIKELY_STERILIZED".equals(String.valueOf(b.get("sterilization_status")));
        if (sterilized) {
            return "LIKELY_STERILIZED";
        }
        if ("NOT_STERILIZED".equals(String.valueOf(a.get("sterilization_status")))
                || "NOT_STERILIZED".equals(String.valueOf(b.get("sterilization_status")))) {
            return "NOT_STERILIZED";
        }
        return UNKNOWN;
    }

    /** First / last seen of the cat cover all of its sightings, including ones attached by this merge. */
    private void refreshSeen(long catId) {
        List<Map<String, Object>> latest = jdbc.queryForList(
                "SELECT occurred_at, latitude, longitude FROM sightings WHERE cat_id = ? ORDER BY occurred_at DESC LIMIT 1",
                catId);
        Timestamp earliest = jdbc.queryForObject(
                "SELECT MIN(occurred_at) FROM sightings WHERE cat_id = ?", Timestamp.class, catId);
        if (latest.isEmpty() || earliest == null) {
            return;
        }
        Map<String, Object> l = latest.get(0);
        jdbc.update("UPDATE cats SET first_seen_at = ? WHERE id = ? AND first_seen_at > ?", earliest, catId, earliest);
        jdbc.update("UPDATE cats SET last_seen_at = ?, last_seen_lat = ?, last_seen_lng = ? "
                        + "WHERE id = ? AND last_seen_at < ?",
                l.get("occurred_at"), l.get("latitude"), l.get("longitude"), catId, l.get("occurred_at"));
    }

    private static Object firstNonNull(Map<String, Object> preferred, Map<String, Object> other, String col) {
        Object v = preferred.get(col);
        return v != null ? v : other.get(col);
    }

    private static boolean truthy(Object v) {
        if (v instanceof Boolean b) {
            return b;
        }
        if (v instanceof Number n) {
            return n.intValue() != 0;
        }
        if (v instanceof byte[] bytes) {
            return bytes.length > 0 && bytes[0] != 0;
        }
        return false;
    }

    /** {@code a} is strictly after {@code b} (timestamps from JDBC; null counts as earliest). */
    private static boolean later(Object a, Object b) {
        if (a == null) {
            return false;
        }
        if (b == null) {
            return true;
        }
        return toInstant(a).isAfter(toInstant(b));
    }

    private static Instant toInstant(Object v) {
        if (v instanceof Timestamp ts) {
            return ts.toInstant();
        }
        if (v instanceof java.time.LocalDateTime ldt) {
            return Timestamp.valueOf(ldt).toInstant();
        }
        if (v instanceof java.time.OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (v instanceof Instant i) {
            return i;
        }
        return Instant.EPOCH;
    }
}
