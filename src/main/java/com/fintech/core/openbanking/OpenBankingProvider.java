package com.fintech.core.openbanking;

import com.fintech.core.openbanking.OpenBankingDtos.ProviderAccountProjection;
import com.fintech.core.openbanking.OpenBankingDtos.ProviderConsentGrant;
import com.fintech.core.wallet.WalletSummary;

import java.util.UUID;

public interface OpenBankingProvider {

    ProviderConsentGrant registerConsent(UUID consentId, UUID customerUserId, String tppId, String scopes);

    void revokeConsent(UUID consentId, String tppId, String providerTokenMasked);

    ProviderAccountProjection fetchMaskedAccountSummary(
            WalletSummary wallet,
            UUID consentId,
            String tppId,
            String providerTokenMasked);
}
