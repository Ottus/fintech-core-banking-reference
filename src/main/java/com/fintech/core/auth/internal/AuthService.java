package com.fintech.core.auth.internal;

import com.fintech.core.auth.AuthPublicApi;
import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.auth.KycTier;
import com.fintech.core.auth.NinStatus;
import com.fintech.core.auth.Role;
import com.fintech.core.auth.internal.AuthDtos.LoginRequest;
import com.fintech.core.auth.internal.AuthDtos.OtpIssueRequest;
import com.fintech.core.auth.internal.AuthDtos.OtpIssueResponse;
import com.fintech.core.auth.internal.AuthDtos.OtpVerifyRequest;
import com.fintech.core.auth.internal.AuthDtos.OtpVerifyResponse;
import com.fintech.core.auth.internal.AuthDtos.RegisterRequest;
import com.fintech.core.auth.internal.AuthDtos.RegisterResponse;
import com.fintech.core.auth.internal.AuthDtos.TokenResponse;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.IdempotencyConflictException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

@Service
public class AuthService implements AuthPublicApi {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    private static final int GCM_IV_LENGTH = 12;
    private static final int GCM_TAG_BITS = 128;
    private static final long OTP_TTL_SECONDS = 300L;

    private final AppUserRepository appUserRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final OtpTokenRepository otpTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final Environment environment;
    private final TransactionTemplate requiresNewTx;
    private final String dummyBcryptHash;

    public AuthService(
            AppUserRepository appUserRepository,
            RefreshTokenRepository refreshTokenRepository,
            OtpTokenRepository otpTokenRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            JwtProperties jwtProperties,
            Environment environment,
            PlatformTransactionManager transactionManager) {
        this.appUserRepository = appUserRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.otpTokenRepository = otpTokenRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.environment = environment;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.dummyBcryptHash = passwordEncoder.encode("dummy-constant-time-secret-2026");
    }

    @Transactional
    public RegisterResponse register(RegisterRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        if (appUserRepository.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new IdempotencyConflictException("Email is already registered");
        }

        String ninBlindIndex = null;
        String ninEncrypted = null;
        NinStatus ninStatus = NinStatus.UNVERIFIED;

        if (request.nin() != null && !request.nin().isBlank()) {
            String trimmedNin = request.nin().trim();
            if (!trimmedNin.matches("^\\d{11}$")) {
                throw new BadRequestException("NIN must be exactly 11 digits");
            }
            byte[] blindIndexKey = deriveSubkey(jwtProperties.getNinHmacSecret(), "nin-blind-index-v1");
            byte[] encKey = deriveSubkey(jwtProperties.getNinHmacSecret(), "nin-aes-gcm-v1");
            ninBlindIndex = hmacSha256Hex(blindIndexKey, trimmedNin);
            ninEncrypted = encryptNin(encKey, trimmedNin);
            ninStatus = NinStatus.VERIFIED;
        }

        UUID userId = UUID.randomUUID();
        String passwordHash = passwordEncoder.encode(request.password());
        AppUserEntity entity = new AppUserEntity(
                userId,
                normalizedEmail,
                passwordHash,
                Role.CUSTOMER,
                KycTier.TIER_1,
                ninStatus,
                ninBlindIndex,
                ninEncrypted,
                Instant.now());

        try {
            appUserRepository.saveAndFlush(entity);
        } catch (DataIntegrityViolationException ex) {
            throw new IdempotencyConflictException("Email is already registered");
        }

        return new RegisterResponse(
                entity.getId(),
                entity.getEmail(),
                entity.getRole(),
                entity.getKycTier(),
                entity.getNinStatus());
    }

    @Transactional
    public TokenResponse login(LoginRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
        AppUserEntity user = appUserRepository.findByEmailIgnoreCase(normalizedEmail).orElse(null);
        if (user == null) {
            passwordEncoder.matches(request.password(), dummyBcryptHash);
            throw new BadCredentialsException("Invalid credentials");
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BadCredentialsException("Invalid credentials");
        }

        UUID sessionId = UUID.randomUUID();
        String accessToken = jwtService.issueAccessToken(user, sessionId);
        String rawRefreshToken = generateOpaqueRefreshToken();

        Instant now = Instant.now();
        RefreshTokenEntity refreshEntity = new RefreshTokenEntity(
                UUID.randomUUID(),
                user.getId(),
                sessionId,
                sha256Hex(rawRefreshToken),
                null,
                now.plusSeconds(jwtProperties.getRefreshTtlSeconds()),
                now);
        refreshTokenRepository.save(refreshEntity);

        return new TokenResponse(
                accessToken,
                rawRefreshToken,
                "Bearer",
                jwtProperties.getAccessTtlSeconds(),
                user.getId(),
                user.getRole(),
                user.getKycTier());
    }

    @Transactional
    public TokenResponse refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw new BadCredentialsException("Missing refresh token");
        }

        String tokenHash = sha256Hex(rawRefreshToken.trim());
        RefreshTokenEntity existing = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new BadCredentialsException("Invalid refresh token"));

        Instant now = Instant.now();
        if (existing.getRevokedAt() != null) {
            requiresNewTx.executeWithoutResult(status ->
                    refreshTokenRepository.revokeFamily(existing.getFamilyId(), now));
            throw new BadCredentialsException("Refresh token reuse detected");
        }

        if (!existing.getExpiresAt().isAfter(now)) {
            throw new BadCredentialsException("Refresh token expired");
        }

        int rotated = refreshTokenRepository.markRotatedIfActive(existing.getId(), now);
        if (rotated == 0) {
            requiresNewTx.executeWithoutResult(status ->
                    refreshTokenRepository.revokeFamily(existing.getFamilyId(), now));
            throw new BadCredentialsException("Refresh token reuse detected");
        }

        AppUserEntity user = appUserRepository.findById(existing.getUserId())
                .orElseThrow(() -> new BadCredentialsException("User not found"));

        String nextRawRefreshToken = generateOpaqueRefreshToken();
        RefreshTokenEntity nextEntity = new RefreshTokenEntity(
                UUID.randomUUID(),
                user.getId(),
                existing.getFamilyId(),
                sha256Hex(nextRawRefreshToken),
                existing.getId(),
                now.plusSeconds(jwtProperties.getRefreshTtlSeconds()),
                now);
        refreshTokenRepository.save(nextEntity);

        String accessToken = jwtService.issueAccessToken(user, existing.getFamilyId());
        return new TokenResponse(
                accessToken,
                nextRawRefreshToken,
                "Bearer",
                jwtProperties.getAccessTtlSeconds(),
                user.getId(),
                user.getRole(),
                user.getKycTier());
    }

    @Transactional
    public void logoutAll(UUID userId) {
        Instant now = Instant.now();
        appUserRepository.incrementTokenVersionAndSetValidAfter(userId, now);
        refreshTokenRepository.revokeAllByUserId(userId, now);
    }

    @Transactional
    public OtpIssueResponse issueStepUpOtp(UUID userId, OtpIssueRequest request) {
        String purpose = (request != null && request.purpose() != null && !request.purpose().isBlank())
                ? request.purpose().trim()
                : "STEP_UP";
        if (purpose.length() > 40) {
            throw new BadRequestException("OTP purpose exceeds maximum length");
        }
        String boundPayloadHash = (request != null && request.boundPayload() != null && !request.boundPayload().isBlank())
                ? sha256Hex(request.boundPayload())
                : null;

        String code = String.format(Locale.ROOT, "%06d", SECURE_RANDOM.nextInt(1_000_000));
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(OTP_TTL_SECONDS);

        UUID otpId = UUID.randomUUID();
        OtpTokenEntity entity = new OtpTokenEntity(
                otpId,
                userId,
                purpose,
                sha256Hex(code),
                boundPayloadHash,
                expiresAt,
                now);
        otpTokenRepository.save(entity);

        boolean isProd = environment.acceptsProfiles(Profiles.of("prod"));
        return new OtpIssueResponse(otpId, expiresAt, isProd ? null : code);
    }

    @Transactional
    public OtpVerifyResponse verifyStepUpOtp(UUID userId, OtpVerifyRequest request) {
        String codeHash = sha256Hex(request.code().trim());
        String boundPayloadHash = (request.boundPayload() != null && !request.boundPayload().isBlank())
                ? sha256Hex(request.boundPayload())
                : null;
        int updated = otpTokenRepository.consumeValidOtp(request.otpId(), userId, codeHash, boundPayloadHash);
        if (updated == 1) {
            return new OtpVerifyResponse(request.otpId(), true);
        }

        requiresNewTx.executeWithoutResult(status ->
                otpTokenRepository.incrementAttemptsIfActive(request.otpId(), userId));

        OtpTokenEntity existing = otpTokenRepository.findByIdAndUserId(request.otpId(), userId).orElse(null);
        if (existing == null) {
            throw new BadCredentialsException("Invalid OTP challenge");
        }
        if (existing.getUsedAt() != null
                || !existing.getExpiresAt().isAfter(Instant.now())
                || existing.getAttempts() >= 5) {
            throw new IdempotencyConflictException("OTP challenge already used, expired, or locked");
        }
        if (existing.getBoundPayloadHash() != null
                && (boundPayloadHash == null
                || !MessageDigest.isEqual(
                existing.getBoundPayloadHash().trim().getBytes(StandardCharsets.UTF_8),
                boundPayloadHash.getBytes(StandardCharsets.UTF_8)))) {
            throw new ResourceForbiddenException("OTP bound payload mismatch");
        }
        throw new BadCredentialsException("Invalid OTP code");
    }

    @Override
    @Transactional(readOnly = true)
    public AuthenticatedActor getActor(UUID userId) {
        AppUserEntity user = appUserRepository.findById(userId)
                .orElseThrow(() -> new ResourceForbiddenException("Actor not found"));
        return new AuthenticatedActor(
                user.getId(),
                user.getEmail(),
                user.getRole(),
                user.getKycTier(),
                new UUID(0L, 0L));
    }

    @Override
    @Transactional(readOnly = true)
    public void requireVerifiedNin(UUID userId) {
        AppUserEntity user = appUserRepository.findById(userId)
                .orElseThrow(() -> new ResourceForbiddenException("Actor not found"));
        if (user.getNinStatus() != NinStatus.VERIFIED) {
            throw new ResourceForbiddenException("Verified NIN required");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isSessionRevoked(UUID userId, UUID sessionId, Instant issuedAt) {
        AppUserEntity user = appUserRepository.findById(userId).orElse(null);
        if (user == null) {
            return true;
        }
        Instant now = Instant.now();
        if (refreshTokenRepository.existsByUserIdAndFamilyId(userId, sessionId)
                && !refreshTokenRepository.existsByUserIdAndFamilyIdAndRevokedAtIsNullAndExpiresAtAfter(
                userId, sessionId, now)) {
            return true;
        }
        return issuedAt != null
                && user.getTokensValidAfter() != null
                && issuedAt.isBefore(user.getTokensValidAfter().truncatedTo(ChronoUnit.SECONDS));
    }

    private static String generateOpaqueRefreshToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(digest);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static byte[] deriveSubkey(String masterSecret, String purpose) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec keySpec = new SecretKeySpec(masterSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(keySpec);
            return mac.doFinal(purpose.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HKDF/HMAC subkey derivation failure", ex);
        }
    }

    private static String hmacSha256Hex(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec keySpec = new SecretKeySpec(key, "HmacSHA256");
            mac.init(keySpec);
            return HEX.formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 failure", ex);
        }
    }

    private static String encryptNin(byte[] aesKeyBytes, String nin) {
        try {
            SecretKeySpec keySpec = new SecretKeySpec(aesKeyBytes, "AES");
            byte[] iv = new byte[GCM_IV_LENGTH];
            SECURE_RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(nin.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[iv.length + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, iv.length);
            System.arraycopy(ciphertext, 0, combined, iv.length, ciphertext.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("AES-GCM encryption failure", ex);
        }
    }
}
