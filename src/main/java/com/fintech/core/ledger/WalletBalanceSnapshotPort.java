package com.fintech.core.ledger;

import java.util.List;

public interface WalletBalanceSnapshotPort {

    List<WalletBalanceSnapshot> fetchWalletSnapshots();
}
