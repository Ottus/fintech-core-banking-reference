package com.fintech.core.payment.internal;

import com.fintech.core.audit.AuditPublicApi;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

@Service
class PaymentAuditService {

    private final AuditPublicApi auditPublicApi;

    PaymentAuditService(AuditPublicApi auditPublicApi) {
        this.auditPublicApi = auditPublicApi;
    }

    @EventListener
    void onPaymentAuditEvent(PaymentAuditEvent event) {
        auditPublicApi.appendAuditEvent("PAYMENT", event.actorId(), event.action(), event.payloadJson());
    }

    record PaymentAuditEvent(String actorId, String action, String payloadJson) {
    }
}
