package com.fintech.core.transfer.internal;

import com.fintech.core.ledger.SettledTransferSnapshot;
import com.fintech.core.ledger.SettledTransferSnapshotPort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Component
public class SettledTransferSnapshotAdapter implements SettledTransferSnapshotPort {

    private final TransferRepository transferRepository;

    public SettledTransferSnapshotAdapter(TransferRepository transferRepository) {
        this.transferRepository = transferRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public List<SettledTransferSnapshot> fetchSettledNipTransfers(Instant from, Instant to) {
        return transferRepository.findSettledNipTransfers(from, to).stream()
                .map(t -> new SettledTransferSnapshot(
                        t.getId(),
                        t.getAmount(),
                        t.getCurrency(),
                        t.getStatus().name()))
                .toList();
    }
}
