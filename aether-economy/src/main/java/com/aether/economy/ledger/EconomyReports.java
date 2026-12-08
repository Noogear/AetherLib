package com.aether.economy.ledger;

import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface EconomyReports {
    record Flow(BigInteger faucet, BigInteger sink, BigInteger p2p) {
        public Flow(BigInteger faucet, BigInteger sink) {
            this(faucet, sink, BigInteger.ZERO);
        }
    }
    record Snapshot(BigInteger supply, Map<TxChannel, Flow> channels) {
        public Snapshot { channels = Map.copyOf(channels); }
    }
    record Balance(UUID player, String playerName, long minor) {
        public Balance(UUID player, long minor) {
            this(player, null, minor);
        }
    }
    record LedgerEntry(long seqId, UUID txId, long timestampMs, TxChannel channel,
                       AccountId account, CurrencyId currency, long deltaMinor,
                       long balanceAfterMinor, UUID actorUuid, String note) {}

    CompletionStage<Snapshot> snapshot(CurrencyId currency, Instant since);
    CompletionStage<List<Balance>> leaderboard(CurrencyId currency, int page);

    default CompletionStage<List<LedgerEntry>> playerHistory(UUID playerUuid, int page, int pageSize) {
        return java.util.concurrent.CompletableFuture.completedFuture(List.of());
    }
}
