package com.fintech.core.payment.internal;

import com.fintech.core.ledger.ExternalSettlementRecord;
import com.fintech.core.ledger.ExternalSettlementReportPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

@Component
public class ExternalSettlementReportAdapter implements ExternalSettlementReportPort {

    private final NipTransactionRepository nipTransactionRepository;

    public ExternalSettlementReportAdapter(NipTransactionRepository nipTransactionRepository) {
        this.nipTransactionRepository = nipTransactionRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ExternalSettlementRecord> fetchSettlementRecords(Instant from, Instant to) {
        Objects.requireNonNull(from, "from must not be null");
        Objects.requireNonNull(to, "to must not be null");
        return nipTransactionRepository.findSettledInWindow(from, to).stream()
                .map(tx -> new ExternalSettlementRecord(
                        tx.getTransferId(),
                        tx.getAmount(),
                        tx.getCurrency(),
                        "SUCCESS"))
                .toList();
    }
}
