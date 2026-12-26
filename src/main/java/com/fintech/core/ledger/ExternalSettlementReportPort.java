package com.fintech.core.ledger;

import java.time.Instant;
import java.util.List;

public interface ExternalSettlementReportPort {

    List<ExternalSettlementRecord> fetchSettlementRecords(Instant from, Instant to);
}
