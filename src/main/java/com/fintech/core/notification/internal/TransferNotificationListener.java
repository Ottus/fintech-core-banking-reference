package com.fintech.core.notification.internal;

import com.fintech.core.shared.PiiMasker;
import com.fintech.core.transfer.TransferCompletedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

@Component
public class TransferNotificationListener {

    private static final Logger log = LoggerFactory.getLogger(TransferNotificationListener.class);

    private final NotificationMessagingService messagingService;

    TransferNotificationListener(NotificationMessagingService messagingService) {
        this.messagingService = messagingService;
    }

    @ApplicationModuleListener
    public void onTransferCompleted(TransferCompletedEvent event) {
        String eventId = "transfer-completed-" + event.transferId();
        String maskedSource = PiiMasker.maskAccountNumber(String.valueOf(event.sourceWalletId()));
        String body = "Transfer %s of %s %s from wallet %s completed."
                .formatted(
                        event.transferId(),
                        event.amount().toPlainString(),
                        event.currency(),
                        maskedSource);

        NotificationPayload payload = new NotificationPayload(
                eventId,
                "IN_APP",
                String.valueOf(event.sourceWalletId()),
                null,
                null,
                "Transfer Completed",
                body);

        messagingService.sendNotification(payload);

        log.info("Queued transfer notification eventId={} wallet={}",
                PiiMasker.sanitizeLog(eventId), PiiMasker.sanitizeLog(maskedSource));
    }
}
