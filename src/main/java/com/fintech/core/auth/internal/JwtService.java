package com.fintech.core.auth.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.auth.KycTier;
import com.fintech.core.auth.Role;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.ParseException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class JwtService {

    private final JwtKeyProvider keyProvider;
    private final JwtProperties properties;
    private final AppUserRepository appUserRepository;
    private final RefreshTokenRepository refreshTokenRepository;

    public JwtService(
            JwtKeyProvider keyProvider,
            JwtProperties properties,
            AppUserRepository appUserRepository,
            RefreshTokenRepository refreshTokenRepository) {
        this.keyProvider = keyProvider;
        this.properties = properties;
        this.appUserRepository = appUserRepository;
        this.refreshTokenRepository = refreshTokenRepository;
    }

    public String issueAccessToken(AppUserEntity user, UUID sessionId) {
        Instant now = Instant.now();
        Instant exp = now.plusSeconds(properties.getAccessTtlSeconds());
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(properties.getIssuer())
                .audience(properties.getAudience())
                .subject(user.getId().toString())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(now))
                .notBeforeTime(Date.from(now))
                .expirationTime(Date.from(exp))
                .claim("sid", sessionId.toString())
                .claim("role", user.getRole().name())
                .claim("kycTier", user.getKycTier().name())
                .claim("email", user.getEmail())
                .claim("tv", user.getTokenVersion())
                .build();
        return keyProvider.sign(claims);
    }

    @Transactional(readOnly = true)
    public Optional<AuthenticatedActor> authenticateToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        try {
            SignedJWT signedJwt = SignedJWT.parse(rawToken);
            if (!JWSAlgorithm.RS256.equals(signedJwt.getHeader().getAlgorithm())) {
                return Optional.empty();
            }
            if (!keyProvider.getKeyId().equals(signedJwt.getHeader().getKeyID())) {
                return Optional.empty();
            }
            if (!keyProvider.verifySignature(signedJwt)) {
                return Optional.empty();
            }

            JWTClaimsSet claims = signedJwt.getJWTClaimsSet();
            if (!properties.getIssuer().equals(claims.getIssuer())) {
                return Optional.empty();
            }
            List<String> audience = claims.getAudience();
            if (audience == null || !audience.contains(properties.getAudience())) {
                return Optional.empty();
            }
            String jti = claims.getJWTID();
            if (jti == null || jti.isBlank()) {
                return Optional.empty();
            }

            Instant now = Instant.now();
            Date exp = claims.getExpirationTime();
            Date nbf = claims.getNotBeforeTime();
            Date iat = claims.getIssueTime();
            if (exp == null || !exp.toInstant().isAfter(now)) {
                return Optional.empty();
            }
            if (nbf == null || nbf.toInstant().isAfter(now)) {
                return Optional.empty();
            }
            if (iat == null) {
                return Optional.empty();
            }

            String sub = claims.getSubject();
            String sidStr = claims.getStringClaim("sid");
            String roleStr = claims.getStringClaim("role");
            String kycStr = claims.getStringClaim("kycTier");
            Long tokenVersion = claims.getLongClaim("tv");
            if (sub == null || sidStr == null || roleStr == null || kycStr == null || tokenVersion == null) {
                return Optional.empty();
            }

            UUID userId = UUID.fromString(sub);
            UUID sessionId = UUID.fromString(sidStr);
            Role.valueOf(roleStr);
            KycTier.valueOf(kycStr);

            AppUserEntity user = appUserRepository.findById(userId).orElse(null);
            if (user == null) {
                return Optional.empty();
            }
            if (tokenVersion.longValue() != user.getTokenVersion()) {
                return Optional.empty();
            }
            if (user.getTokensValidAfter() != null
                    && iat.toInstant().isBefore(user.getTokensValidAfter().truncatedTo(ChronoUnit.SECONDS))) {
                return Optional.empty();
            }
            if (refreshTokenRepository.existsByUserIdAndFamilyId(userId, sessionId)
                    && !refreshTokenRepository.existsByUserIdAndFamilyIdAndRevokedAtIsNullAndExpiresAtAfter(
                    userId, sessionId, now)) {
                return Optional.empty();
            }

            return Optional.of(new AuthenticatedActor(
                    user.getId(),
                    user.getEmail(),
                    user.getRole(),
                    user.getKycTier(),
                    sessionId));
        } catch (ParseException | IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
