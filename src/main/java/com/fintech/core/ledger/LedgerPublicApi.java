package com.fintech.core.ledger;

import com.fintech.core.shared.CurrencyCode;

import java.math.BigDecimal;
import java.util.UUID;

public interface LedgerPublicApi {

    UUID createLedgerAccount(String accountCode, AccountClass accountClass, CurrencyCode currency, boolean allowNegative);

    UUID postBalancedJournal(PostingCommand command);

    BigDecimal getLedgerBalance(UUID ledgerAccountId);

    UUID getSystemAccountId(String accountCode);
}
