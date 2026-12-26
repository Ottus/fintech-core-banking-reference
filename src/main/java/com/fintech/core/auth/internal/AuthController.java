package com.fintech.core.auth.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.auth.internal.AuthDtos.LoginRequest;
import com.fintech.core.auth.internal.AuthDtos.OtpIssueRequest;
import com.fintech.core.auth.internal.AuthDtos.OtpIssueResponse;
import com.fintech.core.auth.internal.AuthDtos.OtpVerifyRequest;
import com.fintech.core.auth.internal.AuthDtos.OtpVerifyResponse;
import com.fintech.core.auth.internal.AuthDtos.RefreshRequest;
import com.fintech.core.auth.internal.AuthDtos.RegisterRequest;
import com.fintech.core.auth.internal.AuthDtos.RegisterResponse;
import com.fintech.core.auth.internal.AuthDtos.TokenResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final String REFRESH_COOKIE_NAME = "refresh_token";

    private final AuthService authService;
    private final JwtProperties jwtProperties;

    public AuthController(AuthService authService, JwtProperties jwtProperties) {
        this.authService = authService;
        this.jwtProperties = jwtProperties;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(@Valid @RequestBody RegisterRequest request) {
        RegisterResponse response = authService.register(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/login")
    public ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        TokenResponse response = authService.login(request);
        ResponseCookie cookie = buildRefreshCookie(response.refreshToken(), jwtProperties.getRefreshTtlSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(response);
    }

    @PostMapping("/refresh")
    public ResponseEntity<TokenResponse> refresh(
            @Valid @RequestBody(required = false) RefreshRequest request,
            @CookieValue(name = REFRESH_COOKIE_NAME, required = false) String cookieRefreshToken) {
        String token = request != null ? request.refreshToken() : cookieRefreshToken;
        TokenResponse response = authService.refresh(token);
        ResponseCookie cookie = buildRefreshCookie(response.refreshToken(), jwtProperties.getRefreshTtlSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(response);
    }

    @PostMapping("/logout-all")
    public ResponseEntity<Void> logoutAll(@AuthenticationPrincipal AuthenticatedActor actor) {
        authService.logoutAll(actor.userId());
        ResponseCookie clearedCookie = buildRefreshCookie("", 0L);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, clearedCookie.toString())
                .build();
    }

    @PostMapping("/step-up/otp")
    public ResponseEntity<OtpIssueResponse> issueOtp(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @Valid @RequestBody(required = false) OtpIssueRequest request) {
        return ResponseEntity.ok(authService.issueStepUpOtp(actor.userId(), request));
    }

    @PostMapping("/step-up/otp/verify")
    public ResponseEntity<OtpVerifyResponse> verifyOtp(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @Valid @RequestBody OtpVerifyRequest request) {
        return ResponseEntity.ok(authService.verifyStepUpOtp(actor.userId(), request));
    }

    @GetMapping("/me")
    public ResponseEntity<AuthenticatedActor> me(@AuthenticationPrincipal AuthenticatedActor actor) {
        return ResponseEntity.ok(actor);
    }

    private static ResponseCookie buildRefreshCookie(String value, long maxAgeSeconds) {
        return ResponseCookie.from(REFRESH_COOKIE_NAME, value)
                .httpOnly(true)
                .secure(true)
                .sameSite("Strict")
                .path("/api/v1/auth")
                .maxAge(maxAgeSeconds)
                .build();
    }
}
