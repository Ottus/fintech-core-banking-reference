package com.fintech.core.auth;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.auth.internal.JwtKeyProvider;
import com.fintech.core.auth.internal.JwtProperties;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class JwtAttackMatrixTest extends IntegrationTestSupport {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private JwtKeyProvider jwtKeyProvider;

    @Autowired
    private JwtProperties jwtProperties;

    @Test
    void rejectsAllJwtAttackVectorsWith401AndAcceptsValidToken() throws Exception {
        String email = "jwt-matrix-" + UUID.randomUUID() + "@fintech.ng";
        String password = "StrongPassword123!";

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s","nin":"12345678901"}
                                """.formatted(email, password)))
                .andExpect(status().isCreated());

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode loginJson = jsonMapper.readTree(loginResult.getResponse().getContentAsString());
        String validToken = loginJson.get("accessToken").asText();
        UUID userId = UUID.fromString(loginJson.get("userId").asText());

        SignedJWT validJwt = SignedJWT.parse(validToken);
        String sid = validJwt.getJWTClaimsSet().getStringClaim("sid");

        // Valid token succeeds
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken))
                .andExpect(status().isOk());

        // 1. Missing token
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized());

        // 2. Malformed token
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer not.a.valid-jwt"))
                .andExpect(status().isUnauthorized());

        // 3. alg: none token
        JWTClaimsSet baseClaims = baseClaims(userId, sid, email, Instant.now().plusSeconds(300), Instant.now());
        PlainJWT plainJwt = new PlainJWT(baseClaims);
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + plainJwt.serialize()))
                .andExpect(status().isUnauthorized());

        // 4. HS256 algorithm confusion using RSA public key bytes as HMAC secret
        byte[] rsaPubBytes = jwtKeyProvider.getPublicKeyEncoded();
        SignedJWT hs256Confused = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.HS256)
                        .keyID(jwtKeyProvider.getKeyId())
                        .type(JOSEObjectType.JWT)
                        .build(),
                baseClaims);
        hs256Confused.sign(new MACSigner(rsaPubBytes));
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + hs256Confused.serialize()))
                .andExpect(status().isUnauthorized());

        // 5. Wrong kid (tampered header kid or mismatched kid)
        String[] parts = validToken.split("\\.");
        String forgedHeaderJson = """
                {"alg":"RS256","typ":"JWT","kid":"wrong-kid-999"}""";
        String forgedHeaderB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(forgedHeaderJson.getBytes(StandardCharsets.UTF_8));
        String wrongKidToken = forgedHeaderB64 + "." + parts[1] + "." + parts[2];
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + wrongKidToken))
                .andExpect(status().isUnauthorized());

        // 6. Wrong issuer
        JWTClaimsSet wrongIssClaims = new JWTClaimsSet.Builder(baseClaims)
                .issuer("evil-issuer")
                .build();
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtKeyProvider.sign(wrongIssClaims)))
                .andExpect(status().isUnauthorized());

        // 7. Wrong audience
        JWTClaimsSet wrongAudClaims = new JWTClaimsSet.Builder(baseClaims)
                .audience("wrong-audience")
                .build();
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtKeyProvider.sign(wrongAudClaims)))
                .andExpect(status().isUnauthorized());

        // 8. Expired token
        Instant past = Instant.now().minusSeconds(120);
        JWTClaimsSet expiredClaims = baseClaims(userId, sid, email, past, past.minusSeconds(60));
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtKeyProvider.sign(expiredClaims)))
                .andExpect(status().isUnauthorized());

        // 9. Not-Before (nbf) in the future
        Instant future = Instant.now().plusSeconds(120);
        JWTClaimsSet futureNbfClaims = new JWTClaimsSet.Builder(baseClaims)
                .notBeforeTime(Date.from(future))
                .build();
        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtKeyProvider.sign(futureNbfClaims)))
                .andExpect(status().isUnauthorized());

        // 10. Revoked sid via logout-all
        mockMvc.perform(post("/api/v1/auth/logout-all")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + validToken))
                .andExpect(status().isUnauthorized());
    }

    private JWTClaimsSet baseClaims(UUID userId, String sid, String email, Instant exp, Instant iatAndNbf) {
        return new JWTClaimsSet.Builder()
                .issuer(jwtProperties.getIssuer())
                .audience(jwtProperties.getAudience())
                .subject(userId.toString())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(iatAndNbf))
                .notBeforeTime(Date.from(iatAndNbf))
                .expirationTime(Date.from(exp))
                .claim("sid", sid)
                .claim("role", Role.CUSTOMER.name())
                .claim("kycTier", KycTier.TIER_1.name())
                .claim("email", email)
                .claim("tv", 0L)
                .build();
    }
}
