package com.fintech.core.auth.internal;

import com.fintech.core.auth.KycTier;
import com.fintech.core.auth.NinStatus;
import com.fintech.core.auth.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.UUID;

public final class AuthDtos {

    private AuthDtos() {
    }

    public record RegisterRequest(
            @Email @NotBlank String email,
            @NotBlank @Size(min = 8, max = 128) String password,
            String nin) {
    }

    public record RegisterResponse(
            UUID userId,
            String email,
            Role role,
            KycTier kycTier,
            NinStatus ninStatus) {
    }

    public record LoginRequest(
            @Email @NotBlank String email,
            @NotBlank String password) {
    }

    public record RefreshRequest(
            @NotBlank String refreshToken) {
    }

    public record TokenResponse(
            String accessToken,
            String refreshToken,
            String tokenType,
            long expiresIn,
            UUID userId,
            Role role,
            KycTier kycTier) {
    }

    public record OtpIssueRequest(
            String purpose,
            String boundPayload) {
    }

    public record OtpIssueResponse(
            UUID otpId,
            Instant expiresAt,
            String devCode) {
    }

    public record OtpVerifyRequest(
            @NotNull UUID otpId,
            @NotBlank String code,
            String boundPayload) {
    }

    public record OtpVerifyResponse(
            UUID otpId,
            boolean verified) {
    }
}
