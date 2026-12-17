package com.catrescue.api.tracking.dto;

import java.time.Instant;
import java.util.List;

/**
 * One individual cat: community records that were identified as the same cat, either automatically (the photo
 * matched an existing cat archive) or by hand (merged on the community page).
 *
 * @param key           stable id of the group (identity cluster of its first record)
 * @param catId         cat archive, when at least one record was matched to one (the smallest id in the group)
 * @param catIds        every cat archive id in the group, so a link to any of them finds this cat
 * @param sterilization {@code TNR_VERIFIED}, {@code LIKELY_INTACT} or {@code UNKNOWN}
 */
public record UniqueCatDto(
        String key,
        Long catId,
        List<Long> catIds,
        String sterilization,
        String addressText,
        String imageUrl,
        int recordCount,
        Instant firstSeenAt,
        Instant lastSeenAt,
        List<UniqueCatRecordDto> records
) {
}
