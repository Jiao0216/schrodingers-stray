package com.catrescue.api.tracking.controller;

import com.catrescue.api.auth.service.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Merging cats is permanent, so anonymous visitors may not do it; a logged-in volunteer or a data token may. */
@SpringBootTest(properties = {
        "cat-rescue.data-access.b-data-token=test-b-token",
        "cat-rescue.data-access.admin-data-token=test-admin-data-token"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CatMergeAccessTest {

    private static final String BODY = """
            {"assessmentIds":["00000000-0000-0000-0000-000000000001","00000000-0000-0000-0000-000000000002"]}""";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JwtService jwtService;

    @Test
    void anonymousMergeNeedsLogin() throws Exception {
        mvc.perform(post("/api/v1/cats/merge").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void wrongTokensNeedLogin() throws Exception {
        mvc.perform(post("/api/v1/cats/merge").contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .header("X-Cat-Rescue-B-Data-Token", "guess")
                        .header("Authorization", "Bearer cg_7_1700000000"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void loggedInVolunteerReachesTheMerge() throws Exception {
        String jwt = jwtService.issue(7L, "volunteer@example.com").token();
        mvc.perform(post("/api/v1/cats/merge").contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isBadRequest());
    }

    @Test
    void institutionTokenReachesTheMerge() throws Exception {
        // Unknown records: the merge itself refuses (400), which shows the request got past the access check.
        mvc.perform(post("/api/v1/cats/merge").contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .header("X-Cat-Rescue-B-Data-Token", "test-b-token"))
                .andExpect(status().isBadRequest());
    }
}
