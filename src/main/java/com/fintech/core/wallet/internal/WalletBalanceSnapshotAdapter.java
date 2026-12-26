package com.fintech.core.wallet.internal;

import com.fintech.core.ledger.WalletBalanceSnapshot;
import com.fintech.core.ledger.WalletBalanceSnapshotPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Component
public class WalletBalanceSnapshotAdapter implements WalletBalanceSnapshotPort {

    private final WalletRepository walletRepository;

    public WalletBalanceSnapshotAdapter(WalletRepository walletRepository) {
        this.walletRepository = walletRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<WalletBalanceSnapshot> fetchWalletSnapshots() {
        return walletRepository.findAllByOrderByIdAsc().stream()
                .map(wallet -> new WalletBalanceSnapshot(
                        wallet.getId(),
                        wallet.getLedgerAccountId(),
                        wallet.getCurrency(),
                        wallet.getBalance()))
                .toList();
    }
}
