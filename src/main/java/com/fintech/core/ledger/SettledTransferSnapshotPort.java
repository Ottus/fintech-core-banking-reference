package com.fintech.core.ledger;

import java.time.Instant;
import java.util.List;

public interface SettledTransferSnapshotPort {

    List<SettledTransferSnapshot> fetchSettledNipTransfers(Instant from, Instant to);
}
