package com.aether.economy.ledger;

import java.util.Map;
import java.util.Objects;

/** O(1) in-memory macro-economic snapshot for real-time M2 and Faucet/Sink telemetry. */
public record MacroSnapshot(
        CurrencyId currency,
        long circulatingSupplyMinor,
        long totalMint24hMinor,
        long totalSink24hMinor,
        long p2pVolume24hMinor,
        Map<TxChannel, ChannelFlow> channels24h
) {
    public record ChannelFlow(long mintMinor, long sinkMinor, long p2pMinor) {}

    public MacroSnapshot {
        Objects.requireNonNull(currency, "currency");
        channels24h = channels24h == null ? Map.of() : Map.copyOf(channels24h);
    }

    /** Faucet / Sink ratio over 24h; {@code Double.POSITIVE_INFINITY} if mint > 0 and sink == 0. */
    public double faucetSinkRatio() {
        if (totalSink24hMinor <= 0L) {
            return totalMint24hMinor <= 0L ? 1.0 : Double.POSITIVE_INFINITY;
        }
        return (double) totalMint24hMinor / (double) totalSink24hMinor;
    }
}
