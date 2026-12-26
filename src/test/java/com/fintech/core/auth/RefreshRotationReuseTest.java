package com.fintech.core.auth;

import com.fintech.core.IntegrationTestSupport;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class RefreshRotationReuseTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Test
    void rotationWorksAndReplayRevokesEntireTokenFamily() throws Exception {
        String email = "refresh-reuse-" + UUID.randomUUID() + "@fintech.ng";
        String password = "StrongPassword123!";

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated());

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();

        String loginSetCookie = loginResult.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(loginSetCookie)
                .isNotNull()
                .contains("HttpOnly")
                .contains("Secure")
                .contains("SameSite=Strict");

        JsonNode loginJson = jsonMapper.readTree(loginResult.getResponse().getContentAsString());
        String refreshToken1 = loginJson.get("refreshToken").asText();

        // Valid rotation 1 -> 2
        MvcResult refreshResult = mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(refreshToken1)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode refreshJson = jsonMapper.readTree(refreshResult.getResponse().getContentAsString());
        String refreshToken2 = refreshJson.get("refreshToken").asText();
        String accessToken2 = refreshJson.get("accessToken").asText();
        assertThat(refreshToken2).isNotBlank().isNotEqualTo(refreshToken1);

        // New access token works before reuse
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken2))
                .andExpect(status().isOk());

        // Replay rotated refreshToken1 -> 401 and revokes entire family
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(refreshToken1)))
                .andExpect(status().isUnauthorized());

        // Subsequent use of valid refreshToken2 in same family -> 401
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"refreshToken":"%s"}
                                """.formatted(refreshToken2)))
                .andExpect(status().isUnauthorized());

        // Session sid in accessToken2 is also revoked
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken2))
                .andExpect(status().isUnauthorized());
    }
}
