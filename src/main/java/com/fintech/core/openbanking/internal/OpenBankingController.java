package com.fintech.core.openbanking.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.openbanking.OpenBankingDtos.AccountSummaryResponse;
import com.fintech.core.openbanking.OpenBankingDtos.ConsentResponse;
import com.fintech.core.openbanking.OpenBankingDtos.CreateConsentRequest;
import com.fintech.core.shared.DomainExceptions.BadRequestException;
import com.fintech.core.shared.DomainExceptions.ResourceForbiddenException;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/openbanking")
public class OpenBankingController {

    private final ConsentService consentService;

    public OpenBankingController(ConsentService consentService) {
        this.consentService = consentService;
    }

    @PostMapping("/consents")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<ConsentResponse> createConsent(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @Valid @RequestBody CreateConsentRequest request) {
        ConsentResponse response = consentService.createConsent(actor, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/consents/{id}/revoke")
    @PreAuthorize("hasAnyRole('CUSTOMER', 'ADMIN')")
    public ResponseEntity<ConsentResponse> revokeConsent(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @PathVariable("id") UUID consentId) {
        return ResponseEntity.ok(consentService.revokeConsent(actor, consentId));
    }

    @GetMapping("/accounts/{walletId}/summary")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<AccountSummaryResponse> getAccountSummary(
            @AuthenticationPrincipal AuthenticatedActor actor,
            @PathVariable("walletId") Long walletId,
            @RequestHeader(name = "X-Consent-Id", required = false) String headerConsentId,
            @RequestParam(name = "consentId", required = false) String queryConsentId) {
        UUID consentId = resolveConsentId(headerConsentId, queryConsentId);
        return ResponseEntity.ok(consentService.getAccountSummary(actor, walletId, consentId));
    }

    private static UUID resolveConsentId(String headerConsentId, String queryConsentId) {
        String headerVal = headerConsentId != null && !headerConsentId.isBlank() ? headerConsentId.trim() : null;
        String queryVal = queryConsentId != null && !queryConsentId.isBlank() ? queryConsentId.trim() : null;

        if (headerVal == null && queryVal == null) {
            throw new ResourceForbiddenException("Access denied");
        }
        if (headerVal != null && queryVal != null && !headerVal.equals(queryVal)) {
            throw new BadRequestException("Conflicting consentId header and query parameter");
        }
        String raw = headerVal != null ? headerVal : queryVal;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Invalid consentId format");
        }
    }
}
