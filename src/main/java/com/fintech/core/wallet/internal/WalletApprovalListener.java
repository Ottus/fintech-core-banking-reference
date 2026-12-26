package com.fintech.core.wallet.internal;

import com.fintech.core.fraud.ApprovalGrantedEvent;
import com.fintech.core.shared.PiiMasker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
public class WalletApprovalListener {

    private static final Logger log = LoggerFactory.getLogger(WalletApprovalListener.class);

    private final WalletService walletService;

    public WalletApprovalListener(WalletService walletService) {
        this.walletService = walletService;
    }

    @ApplicationModuleListener
    public void onApprovalGranted(ApprovalGrantedEvent event) {
        if (event == null || !"UNFREEZE_WALLET".equals(event.actionType()) || event.targetId() == null) {
            return;
        }
        long walletId;
        try {
            walletId = Long.parseLong(event.targetId().trim());
        } catch (NumberFormatException ex) {
            log.warn("Ignoring UNFREEZE_WALLET approvalId={} with invalid targetId={}",
                    PiiMasker.sanitizeLog(String.valueOf(event.approvalId())),
                    PiiMasker.sanitizeLog(event.targetId()));
            return;
        }
        walletService.unfreezeWallet(walletId, event.checkerId(), event.approvalId());
    }
}
