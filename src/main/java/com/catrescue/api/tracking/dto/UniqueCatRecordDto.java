package com.catrescue.api.tracking.dto;

import java.time.Instant;
import java.util.UUID;

/** One community record (photo report) of a {@link UniqueCatDto}, newest first. */
public record UniqueCatRecordDto(
        UUID assessmentId,
        String imageUrl,
        String addressText,
        String sterilization,
        Instant createdAt
) {
}
