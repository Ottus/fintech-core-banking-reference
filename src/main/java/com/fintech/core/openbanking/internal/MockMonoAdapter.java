package com.fintech.core.openbanking.internal;

import com.fintech.core.openbanking.OpenBankingDtos.ProviderAccountProjection;
import com.fintech.core.openbanking.OpenBankingDtos.ProviderConsentGrant;
import com.fintech.core.openbanking.OpenBankingProvider;
import com.fintech.core.shared.PiiMasker;
import com.fintech.core.wallet.WalletSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

@Component
class MockMonoAdapter implements OpenBankingProvider {

    private static final Logger log = LoggerFactory.getLogger(MockMonoAdapter.class);
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final HexFormat HEX = HexFormat.of();
    private static final String PROVIDER_NAME = "MONO_OPEN_BANKING";

    private final RestClient restClient;
    private final boolean liveHttpEnabled;

    MockMonoAdapter(
            RestClient.Builder restClientBuilder,
            @Value("${app.openbanking.mono.base-url:https://api.withmono.com}") String baseUrl,
            @Value("${app.openbanking.mono.live-http-enabled:false}") boolean liveHttpEnabled) {
        // Boot 4.1 RestClient.Builder inherits JdkClientHttpRequestFactory + InetAddressFilter.externalAddresses().
        this.restClient = restClientBuilder
                .baseUrl(baseUrl)
                .build();
        this.liveHttpEnabled = liveHttpEnabled;
    }

    @Override
    public ProviderConsentGrant registerConsent(UUID consentId, UUID customerUserId, String tppId, String scopes) {
        if (liveHttpEnabled) {
            this.restClient.get()
                    .uri("/v2/accounts/auth")
                    .retrieve()
                    .toBodilessEntity();
        }
        byte[] rawBytes = new byte[16];
        SECURE_RANDOM.nextBytes(rawBytes);
        String rawToken = "mono_" + HEX.formatHex(rawBytes);
        String maskedToken = "mono_" + PiiMasker.maskAccountNumber(rawToken);
        log.debug("Registered OpenBanking provider consentId={} tppId={} token={}",
                consentId.toString().replace('\r', ' ').replace('\n', ' '),
                PiiMasker.sanitizeLog(tppId).replace('\r', ' ').replace('\n', ' '),
                PiiMasker.sanitizeLog(maskedToken).replace('\r', ' ').replace('\n', ' '));
        return new ProviderConsentGrant(maskedToken, "GRANTED");
    }

    @Override
    public void revokeConsent(UUID consentId, String tppId, String providerTokenMasked) {
        if (liveHttpEnabled) {
            this.restClient.post()
                    .uri("/v2/accounts/unlink")
                    .retrieve()
                    .toBodilessEntity();
        }
        log.debug("Revoked OpenBanking provider consentId={} tppId={} token={}",
                consentId.toString().replace('\r', ' ').replace('\n', ' '),
                PiiMasker.sanitizeLog(tppId).replace('\r', ' ').replace('\n', ' '),
                PiiMasker.sanitizeLog(providerTokenMasked).replace('\r', ' ').replace('\n', ' '));
    }

    @Override
    public ProviderAccountProjection fetchMaskedAccountSummary(
            WalletSummary wallet,
            UUID consentId,
            String tppId,
            String providerTokenMasked) {
        if (liveHttpEnabled) {
            this.restClient.get()
                    .uri("/v2/accounts/{id}", wallet.publicId())
                    .retrieve()
                    .toBodilessEntity();
        }
        String compactRef = wallet.publicId().toString().replace("-", "");
        String maskedAccountRef = PiiMasker.maskAccountNumber(compactRef);
        String safeTokenMask = providerTokenMasked != null && !providerTokenMasked.isBlank()
                ? providerTokenMasked
                : "mono_****";
        return new ProviderAccountProjection(maskedAccountRef, safeTokenMask, PROVIDER_NAME);
    }
}
