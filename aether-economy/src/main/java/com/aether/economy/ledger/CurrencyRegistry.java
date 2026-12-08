package com.aether.economy.ledger;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class CurrencyRegistry {
    private final List<CurrencySpec> currencies;
    private final Map<String, CurrencySpec> byKey;
    private final CurrencySpec primary;

    public CurrencyRegistry(List<CurrencySpec> currencies) {
        Objects.requireNonNull(currencies, "currencies");
        this.currencies = List.copyOf(currencies);
        Map<String, CurrencySpec> index = new HashMap<>();
        CurrencySpec foundPrimary = null;
        for (int ordinal = 0; ordinal < this.currencies.size(); ordinal++) {
            CurrencySpec spec = Objects.requireNonNull(this.currencies.get(ordinal), "currency");
            if (spec.id().ordinal() != ordinal || index.putIfAbsent(spec.id().key(), spec) != null) {
                throw new IllegalArgumentException("Duplicate key or invalid ordinal: " + spec.id());
            }
            if (spec.vaultPrimary()) {
                if (foundPrimary != null) {
                    throw new IllegalArgumentException("Multiple vaultPrimary currencies declared");
                }
                foundPrimary = spec;
            }
        }
        if (this.currencies.isEmpty()) throw new IllegalArgumentException("Currency registry must not be empty");
        this.byKey = Map.copyOf(index);
        this.primary = foundPrimary != null ? foundPrimary : this.currencies.getFirst();
    }

    public List<CurrencySpec> all() { return currencies; }

    public int size() { return currencies.size(); }

    public CurrencySpec primary() { return primary; }

    public Optional<CurrencySpec> find(String key) {
        if (key == null || key.isBlank()) return Optional.empty();
        return Optional.ofNullable(byKey.get(key));
    }

    public CurrencySpec require(String key) {
        Objects.requireNonNull(key, "key");
        CurrencySpec spec = byKey.get(key);
        if (spec == null) throw new IllegalArgumentException("Unknown currency: " + key);
        return spec;
    }

    public CurrencySpec require(CurrencyId id) {
        Objects.requireNonNull(id, "id");
        if (id.ordinal() < currencies.size()) {
            CurrencySpec spec = currencies.get(id.ordinal());
            if (spec.id().equals(id)) return spec;
        }
        throw new IllegalArgumentException("Unknown currency: " + id);
    }
}
