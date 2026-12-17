package com.catrescue.api.tracking.service;

import com.catrescue.api.domain.AssessmentStatus;
import com.catrescue.api.domain.BranchType;
import com.catrescue.api.dto.AssessmentListItemDto;
import com.catrescue.api.persistence.AssessmentEntity;
import com.catrescue.api.persistence.AssessmentJpaRepository;
import com.catrescue.api.tracking.dto.UniqueCatDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class CatIdentityServiceTest {

    @Autowired
    CatIdentityService service;
    @Autowired
    AssessmentJpaRepository assessments;
    @Autowired
    JdbcTemplate jdbc;

    private final Instant t0 = Instant.parse("2026-08-01T10:00:00Z");

    @BeforeEach
    void clean() {
        assessments.deleteAll();
        jdbc.update("DELETE FROM volunteer_saved_cats");
        jdbc.update("DELETE FROM feeding_records");
        jdbc.update("DELETE FROM sightings");
        jdbc.update("DELETE FROM cats");
    }

    // ---- grouping (no database) ----

    private static AssessmentListItemDto row(UUID id, UUID cluster, Long catId, String neutered, Instant at) {
        return new AssessmentListItemDto(id, "/img/" + id, null, null, "addr " + id, "HEALTHY", neutered, at, null,
                true, cluster, 1, null, false, false, true, false, catId);
    }

    @Test
    void recordsOfOneCatArchiveOrOneClusterAreOneCat() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID(), d = UUID.randomUUID();
        // newest first: d and b were matched to cat 7, c was merged by hand into a's cluster
        List<AssessmentListItemDto> rows = List.of(
                row(d, d, 7L, "LIKELY_INTACT", t0.plusSeconds(40)),
                row(c, a, null, "TNR_VERIFIED", t0.plusSeconds(30)),
                row(b, b, 7L, "LIKELY_INTACT", t0.plusSeconds(20)),
                row(a, a, null, "UNKNOWN", t0.plusSeconds(10)));
        List<UniqueCatDto> cats = CatIdentityService.group(rows).stream().map(CatIdentityService::toUniqueCat).toList();
        assertThat(cats).hasSize(2);
        assertThat(cats.get(0).catId()).isEqualTo(7L);
        assertThat(cats.get(0).catIds()).containsExactly(7L);
        assertThat(cats.get(0).recordCount()).isEqualTo(2);
        assertThat(cats.get(0).sterilization()).isEqualTo("LIKELY_INTACT");
        assertThat(cats.get(1).key()).isEqualTo(a.toString());
        assertThat(cats.get(1).sterilization()).isEqualTo("TNR_VERIFIED");
        assertThat(cats.get(1).addressText()).isEqualTo("addr " + c);
    }

    // ---- merge (H2) ----

    private long cat(Instant lastSeen) {
        jdbc.update("INSERT INTO cats (created_at, updated_at, ear_tipped, first_seen_at, last_seen_at, last_seen_lat, "
                        + "last_seen_lng, sterilization_status) VALUES (?, ?, false, ?, ?, 37.3, -121.9, 'UNKNOWN')",
                ts(t0), ts(t0), ts(lastSeen), ts(lastSeen));
        return jdbc.queryForObject("SELECT MAX(id) FROM cats", Long.class);
    }

    private long sighting(Long catId, Long suggestedCatId, Instant at, double lat) {
        jdbc.update("INSERT INTO sightings (cat_id, suggested_cat_id, body_size, coat_color, pattern_type, created_at, "
                        + "updated_at, occurred_at, dedup_status, ear_tipped, ear_tipped_confidence, "
                        + "feature_extraction_confidence, image_url, latitude, longitude, reporter_user_id) "
                        + "VALUES (?, ?, 'MEDIUM', 'orange', 'tabby', ?, ?, ?, ?, false, 0, 0, '', ?, -121.9, 1)",
                catId, suggestedCatId, ts(at), ts(at), ts(at),
                catId != null ? "NEW_CAT" : "PENDING_REVIEW", lat);
        return jdbc.queryForObject("SELECT MAX(id) FROM sightings", Long.class);
    }

    private UUID assessment(Long sightingId, Instant at) {
        AssessmentEntity e = new AssessmentEntity();
        UUID id = UUID.randomUUID();
        e.setId(id);
        e.setStatus(AssessmentStatus.COMPLETED);
        e.setBranchType(BranchType.GENERAL_GUIDANCE);
        e.setCreatedAt(at);
        e.setUpdatedAt(at);
        e.setIdentityClusterId(id);
        e.setTrackingSightingId(sightingId);
        e.setAddressText("Somewhere " + at);
        assessments.save(e);
        return id;
    }

    private static Timestamp ts(Instant i) {
        return Timestamp.from(i.truncatedTo(ChronoUnit.MILLIS));
    }

    @Test
    void mergeFoldsCatArchivesAndPendingSightingsIntoTheOldestCat() {
        long cat1 = cat(t0.plusSeconds(10));
        long cat2 = cat(t0.plusSeconds(20));
        long s1 = sighting(cat1, null, t0.plusSeconds(10), 37.30);
        long s2 = sighting(cat2, null, t0.plusSeconds(20), 37.31);
        long s3 = sighting(null, cat1, t0.plusSeconds(30), 37.32);  // waiting for review
        UUID a1 = assessment(s1, t0.plusSeconds(10));
        UUID a2 = assessment(s2, t0.plusSeconds(20));
        UUID a3 = assessment(s3, t0.plusSeconds(30));
        UUID a4 = assessment(null, t0.plusSeconds(40));               // no sighting at all
        UUID a5 = assessment(sighting(cat2, null, t0.plusSeconds(50), 37.35), t0.plusSeconds(50));
        UUID other = assessment(null, t0.plusSeconds(60));            // not picked
        jdbc.update("INSERT INTO feeding_records (cat_id, fed_at, created_at) VALUES (?, ?, ?)",
                cat2, ts(t0), ts(t0));
        assertThat(service.uniqueCats()).hasSize(5);

        Map<String, Object> result = service.merge(List.of(a1, a2, a3, a4));

        assertThat(result.get("catId")).isEqualTo(cat1);
        assertThat(result.get("recordCount")).isEqualTo(5);
        assertThat(jdbc.queryForList("SELECT id FROM cats", Long.class)).containsExactly(cat1);
        assertThat(jdbc.queryForList("SELECT cat_id FROM sightings", Long.class)).containsOnly(cat1).hasSize(4);
        assertThat(jdbc.queryForObject("SELECT cat_id FROM feeding_records", Long.class)).isEqualTo(cat1);
        assertThat(jdbc.queryForObject("SELECT last_seen_lat FROM cats WHERE id = ?", Double.class, cat1))
                .isEqualTo(37.35);
        // a5 was not picked but shows cat2, so it comes along; the unpicked record stays its own cat
        List<UniqueCatDto> cats = service.uniqueCats();
        assertThat(cats).hasSize(2);
        assertThat(cats.get(0).key()).isEqualTo(other.toString());
        assertThat(cats.get(1).recordCount()).isEqualTo(5);
        assertThat(cats.get(1).catId()).isEqualTo(cat1);
        assertThat(cats.get(1).key()).isEqualTo(a1.toString());
        assertThat(assessments.findById(a5).orElseThrow().getIdentityClusterId()).isEqualTo(a1);
    }

    @Test
    void mergedCatIsNeverEarTippedButNotSterilized() {
        long older = cat(t0);
        long newer = cat(t0.plusSeconds(10));
        jdbc.update("UPDATE cats SET sterilization_status = 'NOT_STERILIZED', ear_tipped = false WHERE id = ?", older);
        jdbc.update("UPDATE cats SET sterilization_status = 'LIKELY_STERILIZED', ear_tipped = true WHERE id = ?", newer);
        UUID a1 = assessment(sighting(older, null, t0, 37.3), t0);
        UUID a2 = assessment(sighting(newer, null, t0.plusSeconds(10), 37.3), t0.plusSeconds(10));

        service.merge(List.of(a1, a2));

        Map<String, Object> merged = jdbc.queryForMap(
                "SELECT sterilization_status, ear_tipped FROM cats WHERE id = ?", older);
        assertThat(merged.get("sterilization_status")).isEqualTo("LIKELY_STERILIZED");
        assertThat(merged.get("ear_tipped")).isEqualTo(true);
        assertThat(CatIdentityService.mergedSterilization(
                Map.of("sterilization_status", "UNKNOWN", "ear_tipped", false),
                Map.of("sterilization_status", "NOT_STERILIZED", "ear_tipped", false))).isEqualTo("NOT_STERILIZED");
    }

    @Test
    void mergingRecordsOfTheSameCatIsRejected() {
        long cat1 = cat(t0);
        UUID a1 = assessment(sighting(cat1, null, t0, 37.3), t0);
        UUID a2 = assessment(sighting(cat1, null, t0.plusSeconds(5), 37.3), t0.plusSeconds(5));
        assertThatThrownBy(() -> service.merge(List.of(a1, a2)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("already the same cat");
        assertThatThrownBy(() -> service.merge(List.of(a1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
