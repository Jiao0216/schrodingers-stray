package com.catrescue.api.tracking.dto;

import java.util.List;
import java.util.UUID;

/** Community records a person identified as the same cat. */
public record CatMergeRequest(List<UUID> assessmentIds) {
}
