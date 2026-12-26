package com.fintech.core.fraud.internal;

import com.fintech.core.audit.AuditPublicApi;
import com.fintech.core.fraud.KillSwitchService;
import com.fintech.core.shared.CorrelationContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class KillSwitchServiceImpl implements KillSwitchService {

    private final AtomicBoolean nipOutboundHalted = new AtomicBoolean(false);
    private final AuditPublicApi auditPublicApi;

    public KillSwitchServiceImpl(AuditPublicApi auditPublicApi) {
        this.auditPublicApi = auditPublicApi;
    }

    @Override
    public boolean isNipOutboundHalted() {
        return nipOutboundHalted.get();
    }

    @Override
    @Transactional
    public void setNipOutboundHalted(boolean halted) {
        nipOutboundHalted.set(halted);
        String actorId = CorrelationContext.current()
                .map(info -> info.actorId())
                .map(UUID::toString)
                .orElse("SYSTEM");
        auditPublicApi.appendAuditEvent(
                "FRAUD",
                actorId,
                "NIP_KILL_SWITCH_UPDATED",
                "{\"nipOutboundHalted\":" + halted + "}");
    }
}
