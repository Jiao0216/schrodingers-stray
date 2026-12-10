package com.catrescue.api.service;

import com.catrescue.api.dto.AssessmentActionGuidanceDto;
import com.catrescue.api.tracking.dto.ShelterInfoResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** "Suggested next steps" lists TNR shelters near the user's own location, never the seeded San Jose ones far away. */
@SpringBootTest
@ActiveProfiles("test")
class NearbyGuidanceFollowsLocationTest {

    @Autowired
    private AssessmentActionGuidanceService guidance;

    @Autowired
    private FeedingCopyService feedingCopy;

    @Test
    void userInBostonGetsNoSanJoseTnrShelters() {
        AssessmentActionGuidanceDto g = guidance.build("no", "user", 42.3601, -71.0589);
        assertThat(g.showTnrNearby()).isTrue();
        assertThat(g.tnrSheltersNearby()).isEmpty();
    }

    @Test
    void userInSanJoseGetsSeededSheltersWithinTheRadius() {
        AssessmentActionGuidanceDto g = guidance.build("no", "user", 37.3382, -121.8863);
        assertThat(g.tnrSheltersNearby()).isNotEmpty();
        assertThat(g.tnrSheltersNearby())
                .extracting(ShelterInfoResponse::distanceMeters)
                .allSatisfy(m -> assertThat(m).isLessThanOrEqualTo(RescueDirectoryService.CURATED_MAX_KM * 1000));
    }

    @Test
    void neighborPostNamesTheUsersAreaNotSanJose() {
        assertThat(feedingCopy.buildPost("Back Bay, Boston", 42.35, -71.08)).contains("Back Bay, Boston")
                .doesNotContain("San Jose");
        assertThat(feedingCopy.buildPost(null, null, null)).doesNotContain("San Jose");
        assertThat(feedingCopy.buildPostZh(null, null, null)).doesNotContain("圣何塞");
    }
}
