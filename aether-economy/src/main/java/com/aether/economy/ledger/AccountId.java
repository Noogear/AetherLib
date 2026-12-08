package com.aether.economy.ledger;

import java.util.Objects;
import java.util.UUID;

public record AccountId(AccountType type, String ownerKey) implements Comparable<AccountId> {
    public AccountId {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(ownerKey, "ownerKey");
        if (ownerKey.isBlank()) throw new IllegalArgumentException("Empty account owner");
    }

    public static AccountId player(UUID uuid) { return new AccountId(AccountType.PLAYER, uuid.toString()); }
    public static AccountId island(UUID uuid) { return new AccountId(AccountType.ISLAND, uuid.toString()); }
    public static AccountId escrow(UUID uuid) { return new AccountId(AccountType.ESCROW, uuid.toString()); }
    public static AccountId taxSink(String key) { return new AccountId(AccountType.TAX_SINK, key); }
    public static AccountId systemMint(String key) { return new AccountId(AccountType.SYSTEM_MINT, key); }

    @Override
    public int compareTo(AccountId other) {
        int comparison = type.compareTo(other.type);
        return comparison == 0 ? ownerKey.compareTo(other.ownerKey) : comparison;
    }
}
