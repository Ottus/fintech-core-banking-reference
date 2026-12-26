package com.fintech.core.audit;

public interface AuditPublicApi {

    void appendAuditEvent(String shardKey, String actorId, String action, String payloadJson);

    boolean verifyChain(String shardKey);
}
